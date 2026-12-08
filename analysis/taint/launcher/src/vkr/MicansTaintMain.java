package vkr;

import micans.MicansMain;
import micans.plugin.spring.MicroserviceHolder;
import pascal.taie.util.collection.Pair;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Same pipeline as {@link MicansMain}, but passes a YAML taint config to Tai-e
 * (MicansMain declares --taint-config without ever using it).
 *
 * <p>Usage: {@code MicansTaintMain <service> <appPaths> <libPaths> <taintConfig> <outputDir> [cs]},
 * where paths are comma-separated and {@code @file} stands for the paths listed in that file.
 * Several services are analysed together (the whole-system baseline) when {@code <service>} lists
 * them comma-separated and {@code <appPaths>} and {@code <libPaths>} hold one group per service,
 * separated by {@code |}.
 */
public final class MicansTaintMain {

    /**
     * Plugins added to Micans' own; system property {@code vkr.plugins} replaces them (the Micans
     * benchmark runs keep Micans' modelling and add only the channel plugins).
     */
    private static final String DEFAULT_PLUGINS = String.join(",",
            "vkr.plugin.ConstantBranches",
            "vkr.plugin.SpringDataModel",
            "vkr.plugin.ContainerTaint",
            "vkr.plugin.StringConcatTaint",
            "vkr.plugin.FormatArgsTaint",
            "vkr.plugin.ValidatedFieldBarrier",
            "vkr.plugin.ExceptionMessageBarrier",
            "vkr.plugin.NonTextVarBarrier",
            "vkr.plugin.FreshEntityBarrier",
            "vkr.plugin.JdkTaintBarrier",
            "vkr.plugin.JdkBuilderBarrier",
            "vkr.plugin.ListenerEntryPoints",
            "vkr.plugin.ServletEntryPoints",
            "vkr.plugin.ResponseBodySink",
            "vkr.plugin.DebugDump");

    private MicansTaintMain() {
    }

    public static void main(String[] argv) {
        String[] names = argv[0].split(",");
        String[] apps = argv[1].split("\\|");
        String[] libs = argv[2].split("\\|");
        String taintConfig = argv[3];
        String outputDir = argv[4];
        String cs = argv.length > 5 ? argv[5] : "ci";
        if (apps.length != names.length || libs.length != names.length) {
            throw new IllegalArgumentException("one app and one lib group per service expected");
        }

        MicroserviceHolder.clear();
        List<MicroserviceHolder> services = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            services.add(new MicroserviceHolder(names[i], Arrays.asList(apps[i].split(",")), expand(libs[i].split(","))));
        }
        Pair<String, String> paths = MicroserviceHolder.getRunningClassPaths(services);
        // also taints String fields of web-endpoint DTO parameters (AppFirstParamProvider)
        MicansMain.taint = true;

        List<String> args = new ArrayList<>(List.of(
                "-java", "8", "-ap", "--pre-build-ir",
                "--output-dir", outputDir,
                "-acp", paths.first(),
                "-cp", paths.second(),
                "-a", """
                      pta=
                      implicit-entries:false;
                      distinguish-string-constants:app;
                      only-app:false;
                      handle-invokedynamic:true;
                      reflection-inference:null;
                      cs:%s;
                      taint-config:%s;
                      taint-config-providers:[];
                      plugins:[micans.plugin.spring.SpringAnalysis,
                               micans.plugin.rpc.RpcAnalysis,
                               micans.plugin.mbc.MbcAnalysis,
                               %s];
                      time-limit:3600;
                      """.formatted(cs, taintConfig.replace('\\', '/'),
                        System.getProperty("vkr.plugins", DEFAULT_PLUGINS))));
        // vkr patch (ADR-TCI-3): the world cache trades a serialized World for the WorldBuilder
        // phase (vkr.worldCache=rw saves and loads, ro only loads — a PR run must not write).
        // Default off: the benchmark runs stay comparable with Micans as published.
        String worldCache = System.getProperty("vkr.worldCache", "off");
        if (!"off".equals(worldCache)) {
            args.add(0, "--world-cache-mode");
            if ("ro".equals(worldCache)) {
                System.setProperty("vkr.worldCacheReadOnly", "true");
            }
        }
        int status = 0;
        try {
            pascal.taie.Main.main(args.toArray(new String[0]));
            MicroserviceHolder.reportAllStatistics();
        } catch (Throwable t) {
            t.printStackTrace();
            status = 1;
        }
        // Tai-e leaves non-daemon threads behind; without this a failed run never exits
        System.exit(status);
    }

    /**
     * {@code @file} entries are replaced by the paths listed in the file, one per line: the library
     * jars of a service are too many for the Windows command line.
     */
    private static List<String> expand(String[] entries) {
        List<String> paths = new ArrayList<>();
        for (String e : entries) {
            if (!e.startsWith("@")) {
                paths.add(e);
                continue;
            }
            try {
                Files.readAllLines(Path.of(e.substring(1))).stream().filter(l -> !l.isBlank()).forEach(paths::add);
            } catch (IOException x) {
                throw new UncheckedIOException(x);
            }
        }
        return paths;
    }
}
