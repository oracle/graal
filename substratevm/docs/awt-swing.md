# AWT and Swing Support

This page describes Native Image support relevant to developers working with applications that use the Abstract Window Toolkit (AWT) or Swing.
It covers a sample AWT window, the native-image build, runtime artifacts, and the `java.home` system property.
It is not a complete compatibility list for every API in the `java.desktop` module.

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
If the build reports the `AWT` recommendation, analysis included `java.awt` classes but did not find reachability metadata for them.
Use the [Tracing Agent](../../docs/reference-manual/native-image/AutomaticMetadataCollection.md) to collect metadata for the application paths you use.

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
