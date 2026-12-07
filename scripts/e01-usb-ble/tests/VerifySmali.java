import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import brut.androlib.smali.SmaliBuilder;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.writer.builder.DexBuilder;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;

class VerifySmali {
    public static void main(String[] args) throws Exception {
        List<Path> groups;
        try (var items = Files.list(Path.of(args[0]))) {
            groups = items.filter(path -> path.getFileName().toString().matches("smali(_classes[0-9]+)?"))
                    .sorted().toList();
        }
        if (groups.isEmpty()) throw new IllegalArgumentException("No decoded Smali");
        for (Path group : groups) {
            var assembler = new SmaliBuilder(22);
            var dex = new DexBuilder(new Opcodes(22));
            List<Path> files;
            try (var items = Files.walk(group)) {
                files = items.filter(path -> path.toString().endsWith(".smali")).sorted().toList();
            }
            for (Path path : files) {
                if (!assembler.buildFile(path.toFile(), dex)) throw new IllegalArgumentException(path.toString());
            }
            var output = new FileDataStore(new File(args[1], group.getFileName() + ".dex"));
            try {
                dex.writeTo(output);
            } finally {
                output.raf.close();
            }
            System.out.println("PASS " + group.getFileName() + " (" + files.size() + " classes)");
        }
    }
}
