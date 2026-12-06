import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "TruyenQQ.com.vn"
    versionCode = 6
    contentWarning = ContentWarning.SAFE
    source {
        lang = "vi"
        baseUrl {
            custom("https://truyenqq.com.vn")
        }
    }

    deeplink {
        path("/..*")
    }
}
