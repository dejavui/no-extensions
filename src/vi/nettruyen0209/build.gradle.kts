import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "NetTruyen0209"
    theme = "wpcomics"
    versionCode = 9
    contentWarning = ContentWarning.SAFE
    source {
        lang = "vi"
        baseUrl {
            custom("https://nettruyen17s.com")
        }
    }
}
