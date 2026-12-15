import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Cuu Truyen"
    versionCode = 7
    contentWarning = ContentWarning.MIXED
    source {
        lang = "vi"
        baseUrl {
            mirrors(
                "https://cuutruyen.net",
                "https://hetcuutruyen.net",
            )
        }
    }

    deeplink {
        host("cuutruyen.net")
        host("hetcuutruyen.net")
        path("/mangas/.*")
    }
}
