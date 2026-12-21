import ai.platon.cdt.kt.protocol.types.network.Request;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Minimal reproduction for the CDP event deserialization failure observed with moli.
 *
 * The mapper is configured exactly like Browser4base's EventDispatcher.OBJECT_MAPPER
 * (no Kotlin module; unknown properties ignored), and the payload is the shape a
 * non-Chromium CDP implementation (moli 1.1.28) sends: a Network.Request without
 * `initialPriority`.
 */
public class Repro {
    public static void main(String[] args) {
        ObjectMapper mapper = new ObjectMapper()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .configure(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE, true);

        String withoutInitialPriority = "{\"url\":\"https://example.com/\",\"method\":\"GET\","
                + "\"headers\":{},\"referrerPolicy\":\"no-referrer\"}";
        String withInitialPriority = "{\"url\":\"https://example.com/\",\"method\":\"GET\","
                + "\"headers\":{},\"referrerPolicy\":\"no-referrer\",\"initialPriority\":\"High\"}";

        run(mapper, "moli payload (no initialPriority)", withoutInitialPriority);
        run(mapper, "Chromium payload (initialPriority=High)", withInitialPriority);
        String withoutReferrerPolicy = "{\"url\":\"https://example.com/\",\"method\":\"GET\",\"headers\":{},\"initialPriority\":\"High\"}";
        run(mapper, "payload without referrerPolicy", withoutReferrerPolicy);
    }

    private static void run(ObjectMapper mapper, String label, String json) {
        System.out.println("--- " + label);
        try {
            Request request = mapper.readValue(json, Request.class);
            System.out.println("OK: url=" + request.getUrl() + " initialPriority=" + request.getInitialPriority());
        } catch (Exception e) {
            System.out.println("FAILED: " + e.getClass().getName());
            System.out.println("MESSAGE: " + e.getMessage());
            Throwable cause = e.getCause();
            if (cause != null) {
                System.out.println("CAUSE: " + cause.getClass().getName() + ": " + cause.getMessage());
            }
        }
    }
}

