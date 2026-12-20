package boutique;

import java.io.IOException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final StockRepository stocks;
    private final StockService stockService;
    private final PaymentClient payments;
    private final InvoiceWriter invoices;

    public OrderService(OrderRepository orders, StockRepository stocks, StockService stockService, PaymentClient payments, InvoiceWriter invoices) {
        this.orders = orders;
        this.stocks = stocks;
        this.stockService = stockService;
        this.payments = payments;
        this.invoices = invoices;
    }

    /** Runs without any transaction: confirm() is called on the object itself. */
    public void confirmAll(Iterable<Order> list) {
        for (Order order : list) confirm(order);
    }

    @Transactional
    public void confirm(Order order) {
        orders.save(order.confirmed());
        stocks.save(order.stock().less(order.quantity()));
    }

    /** The database connection is held while the bank answers. */
    @Transactional
    public void pay(Order order) {
        orders.save(order.paid());
        payments.charge(order);
    }

    /** The order stays confirmed when the invoice cannot be written. */
    @Transactional
    public void invoice(Order order) throws IOException {
        orders.save(order.invoiced());
        if (order.total().signum() == 0) throw new IOException("Facture vide");
        invoices.write(order);
    }

    /** One refused line cancels every other line. */
    @Transactional
    public void reserve(Order order) {
        for (Line line : order.lines()) {
            try {
                stockService.reserve(line);
            } catch (RuntimeException e) {
                order.skip(line);
            }
        }
        orders.save(order);
    }

    @Transactional(readOnly = true)
    public Order open(Long id) {
        Order order = orders.findById(id).orElseThrow();
        orders.save(order.seen());
        return order;
    }

    public int archive(int year) { return orders.archiveBefore(year); }

    @Transactional
    private void audit(Order order) { orders.save(order.audited()); }

    @Transactional(readOnly = true)
    public long count() { return orders.count(); }

    @Transactional(readOnly = true)
    public Order find(Long id) { return orders.findById(id).orElseThrow(); }
}
