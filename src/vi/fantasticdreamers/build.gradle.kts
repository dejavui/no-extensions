import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "Fantastic Dreamers"
    versionCode = 3
    contentWarning = ContentWarning.SAFE
    source {
        lang = "vi"
        baseUrl = "https://fdreamers.blogspot.com"
    }
}
