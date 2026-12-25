import com.martin.aleksandrov.configuration_management_service.client.ConfigurationClient;
import com.martin.aleksandrov.configuration_management_service.dto.ConfigurationRequest;
import java.util.UUID;

class Example {
    public static void main(String[] args) {
        var client = new ConfigurationClient(System.getenv().getOrDefault("CMS_URL", "http://localhost:18081"),
                () -> System.getenv("APP_SECURITY_ADMIN"));
        String app = "orders-" + UUID.randomUUID();
        var entry = client.create(new ConfigurationRequest(app, "demo", "tax", "enabled"));
        try {
            var current = client.getVersioned(entry.id());
            if (!client.getByKey(app, "demo", "tax").equals(entry)
                    || client.getIfChanged(entry.id(), current.etag()).isPresent()) {
                throw new IllegalStateException("Unexpected lookup or conditional read");
            }
            var changed = client.update(entry.id(), new ConfigurationRequest(app, "demo", "tax", "disabled"),
                    current.etag());
            var page = client.page(app, "demo", "tax", 0, 20, "id", "asc");
            if (!page.content().equals(java.util.List.of(changed))) {
                throw new IllegalStateException("Unexpected page");
            }
            System.out.println("Verified configuration " + entry.id() + " at version " + changed.version());
        } finally {
            client.delete(entry.id(), client.getVersioned(entry.id()).etag());
        }
    }
}
