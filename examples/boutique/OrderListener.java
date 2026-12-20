package boutique;

import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class OrderListener {
    private final StockRepository stocks;
    private final JavaMailSender mails;

    public OrderListener(StockRepository stocks, JavaMailSender mails) { this.stocks = stocks; this.mails = mails; }

    /** Runs after the commit: this write is never committed. */
    @TransactionalEventListener
    public void onPaid(OrderPaid event) { stocks.save(event.stock()); }

    @Transactional
    public void cancel(OrderCancelled event) {
        stocks.save(event.stock());
        mails.send(event.message());
    }
}
