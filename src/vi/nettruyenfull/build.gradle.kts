import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "NetTruyenFull"
    theme = "wpcomics"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    source {
        baseUrl = "https://nettruyenqq2026.com"
        lang = "vi"
    }
}
