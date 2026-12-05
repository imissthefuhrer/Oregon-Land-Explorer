import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;

public class SignRules {
    public static void main(String[] args) throws Exception {
        char[] password = System.getenv("OLE_STORE_PASSWORD").toCharArray();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (java.io.InputStream input = Files.newInputStream(Path.of(System.getenv("OLE_KEYSTORE")))) {
            store.load(input, password);
        }
        PrivateKey key = (PrivateKey) store.getKey("oregon-expanded", password);
        byte[] rules = Files.readAllBytes(Path.of(args[0]));
        long revision = Long.parseLong(args[1]);
        if (revision <= 0) throw new IllegalArgumentException("Revision must be positive");
        Signature signature = Signature.getInstance(key.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA");
        signature.initSign(key);
        signature.update(("OLE-RULES-V1\n" + revision + "\n").getBytes(StandardCharsets.UTF_8));
        signature.update(rules);
        Base64.Encoder b64 = Base64.getEncoder();
        String envelope = "{\"version\":1,\"revision\":" + revision + ",\"rules\":\"" + b64.encodeToString(rules)
            + "\",\"signature\":\"" + b64.encodeToString(signature.sign()) + "\"}\n";
        Files.writeString(Path.of(args[2]), envelope);
    }
}
