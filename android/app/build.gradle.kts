plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release builds take their version from the tag (android-v1.2.3 -> -PzkVersion=1.2.3).
val zkVersion: String = providers.gradleProperty("zkVersion").getOrElse("0.0.0")

/** 1.2.3 -> 1_002_003: grows with every release as long as minor and patch stay under 1000. */
fun versionCodeOf(version: String): Int {
    val parts = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(version)?.groupValues?.drop(1)?.map(String::toInt)
        ?: error("zkVersion must look like 1.2.3, got '$version'")
    val (major, minor, patch) = parts
    require(minor < 1000 && patch < 1000) { "minor and patch must stay under 1000" }
    return maxOf(1, major * 1_000_000 + minor * 1_000 + patch)
}

// Signing comes from the environment (CI decodes the keystore secret into a file).
// Without it a release build is left unsigned; debug builds never need it.
val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

// Push (ZIR-164). The repo is public, so no Firebase config is committed. The four values come from
// ZIRKULAR_FIREBASE_* env vars (CI secrets) or from the google-services.json at
// ~/.config/zirkular/google-services.json (or ZIRKULAR_GOOGLE_SERVICES_JSON), and the relay URL from
// ZIRKULAR_PUSH_RELAY_URL (env or Gradle property). Whatever is missing is an empty string, and the app
// then says push is not available in this build. No google-services plugin, no JSON in the tree.
fun env(name: String): String? = providers.environmentVariable(name).orNull?.trim()?.takeIf { it.isNotEmpty() }

val googleServicesFile: File = File(
    env("ZIRKULAR_GOOGLE_SERVICES_JSON") ?: "${System.getProperty("user.home")}/.config/zirkular/google-services.json",
)

/** The four Firebase values a google-services.json holds, for the client of [appId] when it has one. */
fun firebaseFromJson(file: File, appId: String): Map<String, String> {
    if (!file.isFile) return emptyMap()
    val root = groovy.json.JsonSlurper().parse(file) as? Map<*, *> ?: return emptyMap()
    val info = root["project_info"] as? Map<*, *>
    val clients = (root["client"] as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
    fun packageOf(client: Map<*, *>) = ((client["client_info"] as? Map<*, *>)?.get("android_client_info") as? Map<*, *>)?.get("package_name")
    val client = clients.firstOrNull { packageOf(it) == appId }
        ?: clients.firstOrNull { packageOf(it) == "com.uesteibar.zirkular" }
        ?: clients.firstOrNull()
    val clientInfo = client?.get("client_info") as? Map<*, *>
    val key = ((client?.get("api_key") as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("current_key")
    return mapOf(
        "PROJECT_ID" to info?.get("project_id"),
        "SENDER_ID" to info?.get("project_number"),
        "APPLICATION_ID" to clientInfo?.get("mobilesdk_app_id"),
        "API_KEY" to key,
    ).mapNotNull { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()
}

fun firebaseValue(fromFile: Map<String, String>, name: String): String =
    env("ZIRKULAR_FIREBASE_$name") ?: fromFile[name].orEmpty()

val pushRelayUrl: String =
    (env("ZIRKULAR_PUSH_RELAY_URL") ?: providers.gradleProperty("ZIRKULAR_PUSH_RELAY_URL").orNull?.trim()).orEmpty()

fun javaString(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/** The push BuildConfig fields of one build type; empty strings mean "not configured". */
fun com.android.build.api.dsl.BuildType.pushFields(appId: String) {
    val file = firebaseFromJson(googleServicesFile, appId)
    mapOf(
        "ZK_FIREBASE_PROJECT_ID" to firebaseValue(file, "PROJECT_ID"),
        "ZK_FIREBASE_APPLICATION_ID" to firebaseValue(file, "APPLICATION_ID"),
        "ZK_FIREBASE_API_KEY" to firebaseValue(file, "API_KEY"),
        "ZK_FIREBASE_SENDER_ID" to firebaseValue(file, "SENDER_ID"),
        "ZK_PUSH_RELAY_URL" to pushRelayUrl,
    ).forEach { (name, value) -> buildConfigField("String", name, javaString(value)) }
}

android {
    namespace = "com.uesteibar.zirkular"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.uesteibar.zirkular"
        minSdk = 31
        targetSdk = 37
        versionCode = versionCodeOf(zkVersion)
        versionName = zkVersion
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            pushFields("com.uesteibar.zirkular.debug")
        }
        release {
            pushFields("com.uesteibar.zirkular")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // A JVM test can then run a composition: Compose traces through Android classes.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

/** The app's changelog, as an asset: the APK carries what its releases bring. */
abstract class CopyChangelog : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelog: RegularFileProperty

    @get:OutputDirectory
    abstract val assets: DirectoryProperty

    @TaskAction
    fun copy() {
        changelog.get().asFile.copyTo(assets.file("changelog.json").get().asFile, overwrite = true)
    }
}

androidComponents.onVariants { variant ->
    val copy = tasks.register<CopyChangelog>("copy${variant.name.replaceFirstChar(Char::uppercase)}Changelog") {
        changelog = rootProject.layout.projectDirectory.file("changelog.json")
    }
    variant.sources.assets?.addGeneratedSourceDirectory(copy, CopyChangelog::assets)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.datastore.preferences)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.compose)
    implementation(libs.zxing.core)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation(libs.firebase.messaging)
    implementation(libs.play.services.base)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
}
