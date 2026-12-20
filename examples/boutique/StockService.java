package boutique;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class StockService {
    private final StockRepository stocks;

    public StockService(StockRepository stocks) { this.stocks = stocks; }

    public Stock find(Long id) { return stocks.findById(id).orElseThrow(); }

    public long available(Long id) { return find(id).quantity(); }

    @Transactional
    public void reserve(Line line) { stocks.save(find(line.product()).less(line.quantity())); }

    @Transactional
    public void receive(Line line) { stocks.save(find(line.product()).more(line.quantity())); }
}
