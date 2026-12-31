pluginManagement { repositories { mavenCentral(); google(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { mavenCentral(); google() } }
rootProject.name = "Lucy"
include(":core")
if (System.getenv("LUCY_CORE_ONLY") == null) include(":app")
