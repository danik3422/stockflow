package dev.stockflow.analytics.internal;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import dev.stockflow.analytics.DailySales;
import dev.stockflow.analytics.Sales;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/analytics")
class SalesController {

	private static final int MAX_RANGE_DAYS = 366;

	private final Sales sales;

	SalesController(Sales sales) {
		this.sales = sales;
	}

	/** Sales of one product per day; days without activity are left out. */
	@GetMapping("/daily-sales")
	List<DailySales> dailySales(@RequestParam @NotBlank @Size(max = 64) String sku,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
		// Both ends are included, so the range covers between(from, to) + 1 days.
		if (from.isAfter(to) || ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					"from must not be after to, and the range must be at most " + MAX_RANGE_DAYS + " days");
		}
		return sales.daily(sku, from, to);
	}
}
