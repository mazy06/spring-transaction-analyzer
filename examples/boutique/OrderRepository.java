package boutique;

import org.springframework.data.jpa.repository.*;

public interface OrderRepository extends JpaRepository<Order, Long> {
    @Modifying
    @Query("update Order o set o.archived = true where o.year < :year")
    int archiveBefore(int year);
}
