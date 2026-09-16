package es.wiyarmir.pizco.gradle;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;

/**
 * Configures and builds one CMake target, then copies the built artefact into an output directory
 * Gradle can track.
 *
 * Used for both llama.cpp JNI libraries: the macOS one the {@code jvm} target packages as a
 * resource, and the Android {@code arm64-v8a} one the AAR packages under {@code jniLibs}.
 */
public abstract class CMakeBuild extends DefaultTask {

  /** The directory holding CMakeLists.txt and the shim sources. */
  @InputDirectory
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract DirectoryProperty getSourceDirectory();

  @Input
  public abstract Property<String> getCmakeExecutable();

  @Input
  public abstract Property<String> getMakeProgram();

  /** -D arguments, toolchain file included. */
  @Input
  public abstract ListProperty<String> getDefines();

  @Input
  public abstract Property<String> getTargetName();

  /** The built file's name, for example {@code libpizco_llama_jni.dylib}. */
  @Input
  public abstract Property<String> getArtifact();

  /** Where under the output directory the artefact goes; "" for the root. */
  @Input
  public abstract Property<String> getArtifactDirectory();

  /** CMake's own build tree. Not an output: it holds the fetched llama.cpp and all object files. */
  @Internal
  public abstract DirectoryProperty getCmakeDirectory();

  @OutputDirectory
  public abstract DirectoryProperty getOutputDirectory();

  @Inject
  public abstract ExecOperations getExecOperations();

  @TaskAction
  public void build() throws IOException {
    String cmake = getCmakeExecutable().get();
    if (!new File(cmake).canExecute()) {
      throw new GradleException(
          "cmake is not executable at "
              + cmake
              + ". Install it into the Android SDK named by ANDROID_HOME with "
              + "`sdkmanager \"cmake;<version>\"`; the version is gradle/libs.versions.toml's "
              + "androidCmake.");
    }
    File buildDirectory = getCmakeDirectory().get().getAsFile();
    Files.createDirectories(buildDirectory.toPath());

    List<String> configure = new ArrayList<>();
    configure.add(cmake);
    configure.add("-S");
    configure.add(getSourceDirectory().get().getAsFile().getPath());
    configure.add("-B");
    configure.add(buildDirectory.getPath());
    configure.add("-GNinja");
    configure.add("-DCMAKE_MAKE_PROGRAM=" + getMakeProgram().get());
    configure.addAll(getDefines().get());
    getExecOperations().exec(spec -> spec.commandLine(configure));

    getExecOperations()
        .exec(
            spec ->
                spec.commandLine(
                    cmake, "--build", buildDirectory.getPath(), "--target", getTargetName().get()));

    File built = new File(buildDirectory, getArtifact().get());
    if (!built.isFile()) {
      throw new GradleException("cmake did not produce " + built.getPath());
    }
    File directory = getOutputDirectory().get().getAsFile();
    String subdirectory = getArtifactDirectory().get();
    if (!subdirectory.isEmpty()) {
      directory = new File(directory, subdirectory);
    }
    Files.createDirectories(directory.toPath());
    Files.copy(
        built.toPath(),
        new File(directory, getArtifact().get()).toPath(),
        StandardCopyOption.REPLACE_EXISTING);
  }
}
