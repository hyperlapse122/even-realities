pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { maven { url = uri(providers.gradleProperty("evenRepository").orElse("../sdk/build/repo").get()) }; mavenCentral() }
}
rootProject.name = "EvenRealitiesHostConsumer"
