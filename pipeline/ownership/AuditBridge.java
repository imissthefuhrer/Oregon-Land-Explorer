import org.oregonlandexplorer.ownership.Resolver;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Base64;

public class AuditBridge {
    private static String decode(String value) {
        return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        Resolver resolver;
        try (BufferedReader rules = Files.newBufferedReader(Paths.get(args[0]))) {
            resolver = new Resolver(rules);
        }
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        System.out.println(Resolver.BOUNDARY_METRES);
        while ((line = input.readLine()) != null) {
            String[] fields = line.split("\\t", -1);
            Resolver.Claim first = resolver.claim(decode(fields[1]), Resolver.Role.valueOf(fields[2]), fields[3]);
            if (fields[0].equals("inventory")) {
                Resolver.Entity e = first.entity;
                System.out.println(e == null ? "\tmissing\t" + first.kind :
                    e.id + "\t" + e.category + "\t" + first.kind);
            } else {
                Resolver.Claim second = resolver.claim(decode(fields[4]), Resolver.Role.valueOf(fields[5]), fields[6]);
                Resolver.Comparison result = resolver.compare(first, second, fields[0].equals("interior"));
                System.out.println(result.status + "\t" + result.reason);
            }
        }
    }
}
