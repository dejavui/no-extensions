import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "TheGioiTruyen"
    versionCode = 1
    contentWarning = ContentWarning.SAFE
    source {
        baseUrl = "https://thegioitruyen.vn"
        lang = "vi"
    }

    deeplink {
        path("/..*")
    }
}
