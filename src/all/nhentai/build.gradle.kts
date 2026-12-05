import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "NHentai"
    versionCode = 66
    contentWarning = ContentWarning.NSFW
    libVersion = "1.6"

    listOf("all", "en", "zh", "ja").forEach { sourceLang ->
        source {
            lang = sourceLang
            baseUrl = "https://nhentai.net"
            if (sourceLang == "all") {
                id = 7309872737163460316L
            }
        }
    }

    deeplink {
        host("nhentai.net")
        path("/g/..*")
    }
}
