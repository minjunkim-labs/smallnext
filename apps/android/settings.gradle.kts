// Maven Central은 GitHub Actions 러너처럼 IP를 함께 쓰는 곳에 429를 돌려준다(#437).
// Google의 Maven Central 미러에서 먼저 받고, 미러에 없는 것만 Maven Central에서 받는다.
// 받은 파일은 어느 저장소에서 왔든 gradle/verification-metadata.xml의 sha256과 대조한다.
pluginManagement {
    repositories {
        google()
        // pluginManagement 블록은 따로 평가되어 아래 블록과 값을 나눌 수 없다.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/") { name = "MavenCentralMirror" }
        mavenCentral()
    }
}
rootProject.name = "Smallnext"
include(":app")
