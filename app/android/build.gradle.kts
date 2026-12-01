plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
}

android {
    namespace = "app.blocks"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/rustJni"))

    defaultConfig {
        applicationId = "app.blocks"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.gradleProperty("blocksVersionCode").map(String::toInt).getOrElse(2)
        versionName = providers.gradleProperty("blocksVersionName").getOrElse("0.2.0")
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
}


val rustKernel = rootProject.layout.projectDirectory.dir("kernel")
val rustJni = layout.buildDirectory.dir("generated/rustJni")
val androidNdk = androidComponents.sdkComponents.sdkDirectory.map { it.dir("ndk/${android.ndkVersion}") }
val buildRustAudio by tasks.registering {
    inputs.files(rustKernel.file("Cargo.toml"), rustKernel.file("Cargo.lock"))
    inputs.dir(rustKernel.dir("src"))
    inputs.file(rootProject.layout.projectDirectory.file("sdk/blocks.wit"))
    inputs.property("ndkVersion", android.ndkVersion.orEmpty())
    inputs.property("pageSize", 16384)
    outputs.dir(rustJni)

    doLast {
        val os = System.getProperty("os.name").lowercase()
        val host = when {
            os.startsWith("windows") -> "windows-x86_64"
            os.startsWith("mac") -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val suffix = if (host.startsWith("windows")) ".cmd" else ""
        val clang = androidNdk.get().dir("toolchains/llvm/prebuilt/$host/bin")
        val targets = listOf(
            Triple("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"),
            Triple("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi"),
            Triple("x86_64", "x86_64-linux-android", "x86_64-linux-android"),
        )
        for ((abi, target, compiler) in targets) {
            val linker = clang.file("${compiler}26-clang$suffix").asFile
            check(linker.isFile) { "Android NDK linker missing at $linker" }
            project.exec {
                workingDir(rustKernel.asFile)
                environment("CARGO_TARGET_DIR", rustKernel.dir("target").asFile.absolutePath)
                val cargoTarget = target.uppercase().replace('-', '_')
                environment("CARGO_TARGET_${cargoTarget}_LINKER", linker.absolutePath)
                val cTarget = target.replace('-', '_')
                environment("CC_$cTarget", linker.absolutePath)
                environment("AR_$cTarget", clang.file("llvm-ar").asFile.absolutePath)
                environment("CARGO_TARGET_${cargoTarget}_RUSTFLAGS", "-C link-arg=-Wl,-z,max-page-size=16384")
                val features = if (abi == "armeabi-v7a") emptyList() else listOf("--features", "offline-modules")
                commandLine(listOf("cargo", "build", "--locked", "--release", "--target", target) + features)
            }
            rustKernel.file("target/$target/release/libblocks_kernel.so").asFile
                .copyTo(rustJni.get().file("$abi/libblocks_kernel.so").asFile, overwrite = true)
        }
    }
}

tasks.named("preBuild") { dependsOn(buildRustAudio) }
