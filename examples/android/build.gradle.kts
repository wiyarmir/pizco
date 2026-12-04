plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.android.test) apply false
  alias(libs.plugins.kotlin.compose) apply false
  alias(libs.plugins.kotlin.serialization) apply false
  alias(libs.plugins.ktfmt)
}

ktfmt { googleStyle() }

/**
 * The evidence emulator, pinned by the spec: API 34, AOSP ("default" vendor) system image, 64-bit —
 * arm64-v8a on this host, which is the image the maintainer's SDK already holds under
 * system-images/android-34/default/arm64-v8a. Gradle Managed Devices are headless by default, and
 * the setup task finds an installed image rather than downloading one.
 *
 * It is declared **here**, once, for every Android application module in this build: `:app` and
 * `:deathtest` must run on the same AVD, because Gradle Managed Devices refuses to start a second
 * instance of one AVD (R-135/R-148) and `emulator-guard.sh` names exactly one AVD. Two identical
 * declarations, one per module, would be two chances to drift apart and a guard that is right about
 * only one of them.
 */
subprojects {
  plugins.withId("com.android.application") {
    extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
      testOptions {
        managedDevices {
          allDevices {
            create<com.android.build.api.dsl.ManagedVirtualDevice>("api34") {
              device = "Pixel 6"
              apiLevel = 34
              systemImageSource = "aosp"
              require64Bit = true
            }
          }
        }
      }
    }
  }
}
