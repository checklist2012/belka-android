package yggsocks

import (
	"bufio"
	"context"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"strconv"
	"sync"
	"time"

	"github.com/gologme/log"
	"github.com/yggdrasil-network/yggdrasil-go/src/config"
	"github.com/yggdrasil-network/yggdrasil-go/src/core"
	"github.com/yggdrasil-network/yggstack/src/netstack"
)

type Proxy struct {
	node     *core.Core
	stack    *netstack.YggdrasilNetstack
	listener net.Listener
	cancel   context.CancelFunc
	logFile  *os.File
	leaf     *singlePeer
	done     chan struct{}
	stopOnce sync.Once
}

const maxSocksConns = 64

var nodeSlot = make(chan struct{}, 1)

func GenerateIdentity() []byte {
	return []byte(`{"PrivateKey":"` + hex.EncodeToString(config.GenerateConfig().PrivateKey) + `"}`)
}

func Start(settings []byte, host string, port int) (*Proxy, error) {
	return startInternal(settings, host, port, io.Discard)
}

// StartWithLog — то же, но ядро пишет лог в файл (диагностика подключений
// к пирам на проблемных устройствах; раньше всё уходило в io.Discard).
func StartWithLog(settings []byte, host string, port int, logPath string) (*Proxy, error) {
	out := io.Discard
	var logFile *os.File
	if logPath != "" {
		if f, err := os.OpenFile(logPath, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o600); err == nil {
			logFile = f
			out = f
		}
	}
	proxy, err := startInternal(settings, host, port, out)
	if err != nil {
		fmt.Fprintf(out, "start failed: %v\n", err)
		if logFile != nil {
			_ = logFile.Close()
		}
		return nil, err
	}
	proxy.logFile = logFile
	return proxy, nil
}

func startInternal(settings []byte, host string, port int, logOut io.Writer) (*Proxy, error) {
	select {
	case nodeSlot <- struct{}{}:
	default:
		return nil, fmt.Errorf("Yggdrasil node already running")
	}
	started := false
	defer func() {
		if !started {
			<-nodeSlot
		}
	}()
	cfg := config.GenerateConfig()
	if err := cfg.UnmarshalHJSON(settings); err != nil {
		return nil, err
	}
	target, err := netip.ParseAddr(host)
	if err != nil || !netip.MustParsePrefix("200::/7").Contains(target) || port < 1 || port > 65535 {
		return nil, fmt.Errorf("invalid Belka endpoint")
	}
	options := []core.SetupOption{core.NodeInfoPrivacy(true)}

	logger := log.New(logOut, "", log.LstdFlags)
	if logOut != io.Discard {
		// Только error/warn: info-строки ядра (статус каждого пира) росли
		// файлом лога бесконечно в длинных сессиях. Диагностика при нужде
		// включается одной строкой EnableLevel("info")/("debug") здесь же —
		// код дебага в библиотеках не тронут.
		logger.EnableLevel("error")
		logger.EnableLevel("warn")
	}
	node, err := core.New(cfg.Certificate, logger, options...)
	if err != nil {
		return nil, err
	}
	leaf, err := newSinglePeer(node, cfg.Peers, "", nil)
	if err != nil {
		node.Stop()
		return nil, err
	}
	logger.Infof("node address %s", node.Address())
	stack, err := netstack.CreateYggdrasilNetstack(node)
	if err != nil {
		node.Stop()
		return nil, err
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		stack.Close()
		node.Stop()
		return nil, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() { defer close(done); leaf.run(ctx) }()
	endpoint := net.JoinHostPort(target.String(), strconv.Itoa(port))
	conns := make(chan struct{}, maxSocksConns)
	go func() {
		for {
			client, err := listener.Accept()
			if err != nil {
				return
			}
			select {
			case conns <- struct{}{}:
				go func(c net.Conn) {
					defer func() { <-conns }()
					stopClose := context.AfterFunc(ctx, func() { _ = c.Close() })
					defer stopClose()
					handleSocks(c, func() (net.Conn, error) {
						deadline, finish := context.WithTimeout(ctx, 20*time.Second)
						defer finish()
						gen := leaf.snapshot()
						conn, err := stack.DialContext(deadline, "tcp", endpoint)
						leaf.observe(gen, err)
						if err != nil {

							return nil, err
						}
						return conn, nil
					}, target, port, endpoint, logOut)
				}(client)
			default:
				_ = client.Close()
			}
		}
	}()
	started = true
	return &Proxy{node: node, stack: stack, listener: listener, cancel: cancel, leaf: leaf, done: done}, nil
}

// Минимальный SOCKS5 вместо things-go: его SendReply на успех кладёт
// IPv6 bound-адрес (atyp=4, 28 байт), а Android-реализация SOCKS в libcore,
// через которую работает OkHttp, такой reply не дочитывает полностью —
// остатки reply попадают в TLS-поток, и Conscrypt падает на первом же
// заголовке записи («Unable to parse TLS packet header»). curl и десктопный
// OpenSSL atyp=4 понимают, поэтому баг был виден только на Android.
// Наш сервер всегда отвечает atyp=1 (0.0.0.0:0) — 10 байт, понятных всем.
func handleSocks(client net.Conn, dial func() (net.Conn, error), target netip.Addr, targetPort int, endpoint string, logOut io.Writer) {
	defer client.Close()
	_ = client.SetDeadline(time.Now().Add(30 * time.Second))
	br := bufio.NewReader(client)
	reply := func(rep byte) {
		client.Write([]byte{5, rep, 0, 1, 0, 0, 0, 0, 0, 0})
	}
	hdr := make([]byte, 2)
	if _, err := io.ReadFull(br, hdr); err != nil || hdr[0] != 5 {
		return
	}
	methods := make([]byte, int(hdr[1]))
	if _, err := io.ReadFull(br, methods); err != nil {
		return
	}
	noAuth := false
	for _, m := range methods {
		if m == 0 {
			noAuth = true
		}
	}
	if !noAuth {
		client.Write([]byte{5, 0xFF})
		return
	}
	if _, err := client.Write([]byte{5, 0}); err != nil {
		return
	}
	req := make([]byte, 4)
	if _, err := io.ReadFull(br, req); err != nil || req[0] != 5 {
		return
	}
	if req[1] != 1 { // только CONNECT
		reply(7)
		return
	}
	var addrStr string
	switch req[3] {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(br, b); err != nil {
			return
		}
		addrStr = net.IP(b).String()
	case 3:
		lb := make([]byte, 1)
		if _, err := io.ReadFull(br, lb); err != nil {
			return
		}
		b := make([]byte, int(lb[0]))
		if _, err := io.ReadFull(br, b); err != nil {
			return
		}
		addrStr = string(b)
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(br, b); err != nil {
			return
		}
		addrStr = net.IP(b).String()
	default:
		reply(8)
		return
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(br, pb); err != nil {
		return
	}
	reqPort := int(binary.BigEndian.Uint16(pb))
	parsed, err := netip.ParseAddr(addrStr)
	if err != nil || parsed != target || reqPort != targetPort {
		reply(5) // connection refused: назначения вне Belka не обслуживаем
		return
	}
	upstream, err := dial()
	if err != nil {
		reply(5)
		return
	}
	defer upstream.Close()
	reply(0)
	_ = client.SetDeadline(time.Time{})
	done := make(chan struct{}, 2)
	go func() {
		io.Copy(upstream, br)
		done <- struct{}{}
	}()
	go func() {
		io.Copy(client, upstream)
		done <- struct{}{}
	}()
	<-done
}

func (p *Proxy) Port() int { return p.listener.Addr().(*net.TCPAddr).Port }

func (p *Proxy) ActivePeer() string { return p.leaf.lastGood() }

func (p *Proxy) Stop() {
	p.stopOnce.Do(func() {
		defer func() { <-nodeSlot }()
		p.cancel()
		_ = p.listener.Close()
		<-p.done
		p.stack.Close()
		p.node.Stop()
		if p.logFile != nil {
			_ = p.logFile.Close()
			p.logFile = nil
		}
	})
}
