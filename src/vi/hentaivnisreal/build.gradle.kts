import io.github.keiyoushi.gradle.api.ContentWarning

plugins {
    alias(kei.plugins.extension)
}

keiyoushi {
    name = "HentaiVN Is Real"
    versionCode = 3
    contentWarning = ContentWarning.NSFW
    source {
        baseUrl {
            custom("https://hentaivnreal.com")
        }
        lang = "vi"
    }

    deeplink {
        path("/truyen/..*")
    }
}
