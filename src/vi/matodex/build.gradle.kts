import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "MatoDex"
    versionCode = 2
    contentWarning = ContentWarning.SAFE
    source {
        lang = "vi"
        baseUrl = "https://mato.suicaodex.com"
    }
}
