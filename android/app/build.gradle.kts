import org.gradle.api.GradleException

plugins {
    id("com.android.application")
}

// 设备端组件不在仓库里（见 README §2）：构建时从上游克隆目录复制进 APK assets。
val upstreamRaw = (findProperty("upstream") as String?)?.let { file(it) }
    ?: file(System.getenv("EBG_REPO") ?: rootProject.projectDir.resolve("../_ebg/IonStack-EBG-main/repro").path)
// 同时接受上游仓库根目录（含 repro/bin/...）和 repro 目录（含 bin/...）。
val upstream = upstreamRaw.canonicalFile.let { cand ->
    val repro = cand.resolve("repro")
    if (!cand.resolve("bin/cve-2026-43499").isFile && repro.resolve("bin/cve-2026-43499").isFile) {
        repro.canonicalFile
    } else {
        cand
    }
}
val payloadAssets = layout.buildDirectory.dir("payload-assets")
val repoRoot = rootProject.projectDir.resolve("..").canonicalFile
val lsposedScript = repoRoot.resolve("ebg-lsposed.sh")

val payloadBins = listOf("magisk", "magisk32", "magiskboot", "magiskinit", "magiskpolicy", "busybox")
val payloadSh = listOf(
    "addon.d.sh", "app_functions.sh", "boot_patch.sh", "module_installer.sh",
    "uninstaller.sh", "util_functions.sh"
)
val requiredPayload = listOf(
    "bin/cve-2026-43499", "bin/hu", "bin/slide-ebg.so",
    "payload/magisk-43499-device.sh"
) + payloadBins.map { "payload/magisk-payload/arm64-v8a/$it" } +
    payloadSh.map { "payload/magisk-payload/assets/$it" }

val syncPayload = tasks.register<Copy>("syncPayload") {
    doFirst {
        if (!lsposedScript.isFile) {
            throw GradleException("缺少设备端脚本：" + lsposedScript)
        }
        val missing = requiredPayload.filter { !upstream.resolve(it).isFile }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "缺少设备端组件（" + upstream + "）：" + missing.joinToString(", ") + "\n" +
                    "先按 README §2 克隆上游：git clone https://github.com/WM-BT/IonStack-EBG _ebg/IonStack-EBG-main"
            )
        }
    }
    from(upstream.resolve("bin")) {
        include("cve-2026-43499", "hu", "slide-ebg.so")
    }
    from(upstream.resolve("payload/magisk-payload/arm64-v8a")) {
        into("magisk-adb")
    }
    from(upstream.resolve("payload/magisk-payload/assets")) {
        into("magisk-adb/assets")
    }
    from(upstream.resolve("payload/magisk-43499-device.sh")) {
        into("magisk-adb")
        rename { "setup.sh" }
    }
    from(lsposedScript)
    into(payloadAssets.map { it.dir("payload") })
}

android {
    namespace = "com.kt2960.ebgtemproot"
    applicationVariants.all {
        val variant = this
        outputs.all {
            val out = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            out.outputFileName = "EBGTempRoot-v${variant.versionName}-${variant.buildType.name}.apk"
        }
    }

    compileSdk = 35

    defaultConfig {
        applicationId = "com.kt2960.ebgtemproot"
        minSdk = 26
        targetSdk = 33
        versionCode = 3
        versionName = "1.2.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].assets.srcDir(payloadAssets)

    androidResources {
        noCompress += listOf("so", "sh")
    }
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(syncPayload)
}

dependencies {
    // 12.2.0 仍提供 Shizuku.newProcess（13.x 已移除该 API，无法直接执行命令）
    implementation("dev.rikka.shizuku:api:12.2.0")
    implementation("dev.rikka.shizuku:provider:12.2.0")
    // provider 12.2.0 带的 annotation 1.3.0 太旧，与新版 SDK 编译不兼容
    implementation("androidx.annotation:annotation:1.9.1")
}