package space.djparkour.belka

/**
 * Единственное место с адресами серверов Belka в Android-сборке.
 * Свой форк: поменяй URL здесь (Clearnet — свой VPS-домен,
 * Yggdrasil — Ygg-адрес своего роутера с Belka на порту 8443).
 */
internal object ServerConfig {
    const val CLEAR_URL = "https://belka.djparkour.space"
    const val YGG_URL = "https://[200:da75:eb68:e589:12a9:ce76:3092:a3c8]:8443"

    /**
     * Единый список инстансов для экрана выбора сервера: один JSON-файл
     * в репозитории belka-android (корень). Админы добавляют инстанс одной
     * строкой {"name": "...", "url": "..."} в массив clearnet или ygg —
     * клиенты подхватят список сами при следующем открытии экрана выбора.
     * checklist2012 замени на GitHub-аккаунт владельца репозиториев при публикации.
     */
    const val INSTANCES_GITHUB_URL =
        "https://raw.githubusercontent.com/checklist2012/belka-android/main/instances.json"

    /** Дополнительные списки по типам серверов: каждый репозиторий держит свой. */
    const val CLEARNET_INSTANCES_URL =
        "https://raw.githubusercontent.com/checklist2012/belka-clearnet/main/instances.json"
    const val YGGDRASIL_INSTANCES_URL =
        "https://raw.githubusercontent.com/checklist2012/belka-yggdrasil/main/instances.json"
}
