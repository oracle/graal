# AWT and Swing Support

This page describes Native Image support relevant to developers working with applications that use the Abstract Window Toolkit (AWT) or Swing.
It covers a sample AWT window, the native-image build, runtime artifacts, and the `java.home` system property.
It is not a complete compatibility list for every API in the `java.desktop` module.

## Platform and Release Scope

The recorded validation is limited to the following environments.
The Windows result is from a related AWT window reproducer; the exact sample below has not been validated successfully on every listed platform.

| Platform | GraalVM or JDK Version Recorded | Observed Result |
| --- | --- | --- |
| Windows | Oracle GraalVM 25+37.1 | A related AWT window reproducer built with Tracing Agent metadata opened and closed successfully, using both the console and Windows GUI subsystems. It did not require `java.home`. A build without metadata was not validated. |
| Linux | Oracle GraalVM 25.7.0-dev+4.1 | The sample opened a visible window on HotSpot and exited with code 0 after a normal close. The native executable, built with fresh metadata collected using the same JVM and launched with `java.home` set to that GraalVM JDK directory, also opened a visible window and closed normally without error output. |
| macOS | No release validated | No build or window run has been validated for this sample. |

Current development sources include Darwin AWT library and shim support.
The [non-headless desktop smoke test](../src/com.oracle.svm.test.junit.desktop/src/com/oracle/svm/test/junit/desktop/NonHeadlessJavaDesktopTest.java) currently requires Linux and `DISPLAY`; it does not open this sample window or validate macOS windowing.
These observations do not establish a minimum supported GraalVM release or compatibility with other releases and platforms.

The shell examples below use Linux command syntax and paths.
Windows launch commands are shown separately in PowerShell syntax.

## Sample AWT Window

The following program opens an AWT window.
Closing the window disposes it and lets the application exit.
Swing uses AWT for its windowing and shares the native desktop libraries described on this page.

```java
import java.awt.BorderLayout;
import java.awt.EventQueue;
import java.awt.Frame;
import java.awt.Label;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

public final class AwtWindow {
    public static void main(String[] args) {
        EventQueue.invokeLater(() -> {
            Frame frame = new Frame("Native Image AWT");
            frame.add(new Label("Hello from AWT"), BorderLayout.CENTER);
            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent event) {
                    frame.dispose();
                }
            });
            frame.pack();
            frame.setLocationByPlatform(true);
            frame.setVisible(true);
        });
    }
}
```

## Build and Run the Native Executable

### Plain Build

Compile the program with the GraalVM JDK, then build a native executable without reachability metadata:

```shell
javac -d out AwtWindow.java
native-image -cp out AwtWindow -o AwtWindow
```

Run the executable from a desktop session:

```shell
./AwtWindow
```

On Windows, run the executable from PowerShell:

```powershell
.\AwtWindow.exe
```

The executable needs access to a graphical display.
If you run it in a headless environment, it cannot show a window.

However, in many circumstances the above will not be good enough.
Your application is likely running into one of the following errors:
* `java.lang.NoClassDefFoundError: java/awt/GraphicsEnvironment` => collect reachability metadata (see below)
* `java.lang.Error: java.home property not set` => set the java.home property (see below)

### Collect Reachability Metadata

AWT uses JNI and other dynamic access to initialize its platform-specific desktop libraries.
The build reports the `AWT` recommendation when the current image layer registers the `awt` native library but has no JNI class registration whose name starts with `java.awt` or `sun.awt`.
Any such registration suppresses the recommendation, even if other required registrations are missing.
The absence of the recommendation therefore does not establish that the metadata is complete.
Use the [Tracing Agent](../../docs/reference-manual/native-image/AutomaticMetadataCollection.md) to collect metadata for the application paths you use.
If AWT initialization fails, for example with `NoClassDefFoundError: java/awt/GraphicsEnvironment`, collect or refresh the metadata and rebuild even if the build showed no `AWT` recommendation.

Run your application on the JVM with the agent on the target operating system and in a desktop session.
Exercise the AWT window or the Swing screens and Look and Feels that you plan to use, then close the application so the agent can write its output.
The agent records only the dynamic accesses exercised during that run.

For the AWT sample, collect metadata and rebuild it as follows:

```shell
javac -d out AwtWindow.java
java -agentlib:native-image-agent=config-output-dir=metadata -cp out AwtWindow
native-image -H:ConfigurationFileDirectories=metadata -cp out AwtWindow -o AwtWindow
```

The agent writes `metadata/reachability-metadata.json`.
For a Swing application, use its main class and exercise each relevant Look and Feel and UI path during the agent run.
Review the generated metadata before using it to build the native executable.

### Set `java.home`

For a regular native executable, Native Image does not preserve the build-time JDK's `java.home` value.
If you do not provide a run-time value, `System.getProperty("java.home")` returns `null`.

Some AWT and Swing features, e.g. fonts, might require files under `java.home`.
After collecting the AWT metadata, run the sample with `java.home` set to a JDK that contains a compatible font configuration:

```shell
./AwtWindow -Djava.home=/path/to/jdk
```

The exact files required depend on the platform, JDK, and UI paths.
Of course, it suffices to actually provide the required files, not all the files in a JDK.
In a future version of GraalVM Native Image we strive to identify and package the respective files automatically.

On Windows PowerShell, quote the property argument when the path contains spaces:

```powershell
.\AwtWindow.exe '-Djava.home=C:\Program Files\GraalVM\jdk'
```

Set `java.home` when your application needs to read files from a JDK installation.
For example, to read JDK modules through the `jrt:` file system, build with `-H:+AllowJRTFileSystem` and set `java.home` at run time to a JDK that contains `lib/modules`.
AWT and Swing font initialization do not require `-H:+AllowJRTFileSystem`.

For more information, see [runtime troubleshooting](../../docs/reference-manual/native-image/guides/troubleshoot-run-time-errors.md).

## Native Libraries and Shims

The build may produce additional JDK native libraries and shims for AWT support.
Keep these files with the native executable when you deploy it.
To generate a machine-readable list of build artifacts, add `-H:+GenerateBuildArtifactsFile` to the `native-image` command.
See the [build artifacts documentation](../../docs/reference-manual/native-image/BuildOutput.md#glossary-build-artifacts) for details.

### Linux Runtime Dependencies

On Linux, the JDK's `libawt_xawt.so` also depends on system X11 client libraries.
Native Image does not include these system libraries among the copied JDK artifacts.
Install the runtime packages providing the following shared libraries, including their dependencies, on the target machine or in the container that runs the executable:

| Shared Library | Ubuntu 24.04 Runtime Package |
| --- | --- |
| `libX11.so.6` | [libx11-6](https://packages.ubuntu.com/noble/libx11-6) |
| `libXext.so.6` | [libxext6](https://packages.ubuntu.com/noble/libxext6) |
| `libXi.so.6` | [libxi6](https://packages.ubuntu.com/noble/libxi6) |
| `libXrender.so.1` | [libxrender1](https://packages.ubuntu.com/noble/libxrender1) |
| `libXtst.so.6` | [libxtst6](https://packages.ubuntu.com/noble/libxtst6) |

Package names vary by distribution; use packages for the executable's architecture.
Missing system libraries can cause an AWT library load failure even when a graphical display is available and all generated JDK artifacts are present.

To inspect dependencies on the target machine, run `ldd` on the packaged AWT library, adjusting the path to its deployed location:

```shell
ldd ./libawt_xawt.so
```

Resolve entries marked `not found` before launching the application.
The exact dependencies depend on the JDK build and the desktop features used; inspect the other packaged native libraries if loading still fails.

## Windows GUI Executable (avoid console window)

On Windows, Native Image creates an executable with the console subsystem by default.
For an AWT or Swing application that should start without a console window, you can change the executable to the Windows GUI subsystem with the Visual Studio `EditBin` tool:

```bat
editbin /SUBSYSTEM:WINDOWS SwingApp.exe
```

Native Image's generated `java.dll` and `jvm.dll` shims import functions from the executable by filename.
Keep the executable basename unchanged when you copy or package it with those shims, and keep the generated DLLs beside the executable.
If you need both console and GUI variants, build one image and copy the executable and its DLLs to separate directories, keeping the same executable basename in each directory.
Apply `EditBin` only to the GUI copy.
`EditBin` is available with the Visual Studio C++ tools.

### Launch With `java.home`

Changing the subsystem with `EditBin` does not embed runtime arguments in the executable.
Double-clicking the executable in File Explorer supplies no arguments, so applications that require `java.home` can still fail during initialization.

For these applications, create a Windows shortcut to the GUI executable and open the shortcut's Properties dialog.
Set its Target field to the executable path followed by the quoted property argument, for example:

```text
"C:\Program Files\MyApp\SwingApp.exe" "-Djava.home=C:\Program Files\MyApp\jdk"
```

Replace the example paths with your installed executable and a JDK location containing the compatible files described in [Set `java.home`](#set-javahome).
Use double quotes in the shortcut Target field so paths containing spaces remain single arguments.
Launch the application through this shortcut.

If an installer creates the shortcut, configure its executable path as _C:\Program Files\MyApp\SwingApp.exe_ and its arguments as `"-Djava.home=C:\Program Files\MyApp\jdk"`.
Include the same argument in any installer action that launches the application after installation.
