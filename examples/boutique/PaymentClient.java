package boutique;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class PaymentClient {
    private final RestClient client;

    public PaymentClient(RestClient client) { this.client = client; }

    public Receipt charge(Order order) {
        return client.post().uri("/charges").body(order.total()).retrieve().body(Receipt.class);
    }
}
