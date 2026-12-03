import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Copia un APK conservando el método de compresión de cada entrada y añade los .dex.
 * Uso: AddDex base.apk <carpeta con classes*.dex | classes.dex> salida.apk
 */
public class AddDex {
    public static void main(String[] a) throws Exception {
        List<Path> dexes = new ArrayList<>();
        Path src = Paths.get(a[1]);
        if (Files.isDirectory(src)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(src, "classes*.dex")) {
                for (Path p : ds) dexes.add(p);
            }
            dexes.sort(Comparator.comparing(p -> p.getFileName().toString().length() * 1000
                    + p.getFileName().toString().compareTo("")));
        } else {
            dexes.add(src);
        }
        try (ZipFile in = new ZipFile(a[0]);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(a[2]))) {
            Enumeration<? extends ZipEntry> en = in.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                byte[] data;
                try (InputStream is = in.getInputStream(e)) { data = is.readAllBytes(); }
                put(out, e.getName(), data, e.getMethod() == ZipEntry.STORED);
            }
            for (Path p : dexes) put(out, p.getFileName().toString(), Files.readAllBytes(p), false);
        }
    }

    static void put(ZipOutputStream out, String name, byte[] data, boolean stored) throws IOException {
        ZipEntry o = new ZipEntry(name);
        if (stored) {
            CRC32 crc = new CRC32();
            crc.update(data);
            o.setMethod(ZipEntry.STORED);
            o.setSize(data.length);
            o.setCompressedSize(data.length);
            o.setCrc(crc.getValue());
        }
        out.putNextEntry(o);
        out.write(data);
        out.closeEntry();
    }
}
