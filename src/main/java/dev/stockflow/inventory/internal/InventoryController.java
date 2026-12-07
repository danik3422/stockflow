package dev.stockflow.inventory.internal;

import java.net.URI;
import java.util.List;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.StockLevel;
import dev.stockflow.inventory.StockMovement;
import dev.stockflow.inventory.UnknownSkuException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
class InventoryController {

	private static final int MAX_PAGE_SIZE = 500;

	private final Inventory inventory;

	InventoryController(Inventory inventory) {
		this.inventory = inventory;
	}

	record NewProduct(@NotBlank @Size(max = 64) @Pattern(regexp = Inventory.SKU_PATTERN) String sku, @NotBlank @Size(max = 255) String name,
			@Min(0) @Max(1_000_000) int quantity, @Min(0) @Max(1_000_000) int reorderPoint) {
	}

	record Restock(@Positive @Max(1_000_000) int quantity) {
	}

	record ReorderPoint(@Min(0) @Max(1_000_000) int reorderPoint) {
	}

	@GetMapping
	List<StockLevel> all() {
		return inventory.levels();
	}

	/** Products that should be reordered now. */
	@GetMapping("/low-stock")
	List<StockLevel> lowStock() {
		return inventory.lowStock();
	}

	@GetMapping("/{sku}")
	StockLevel one(@PathVariable String sku) {
		return inventory.level(sku).orElseThrow(() -> new UnknownSkuException(sku));
	}

	/** Journal page, oldest first. Pass the last {@code id} you received as {@code after} for the next page. */
	@GetMapping("/{sku}/movements")
	List<StockMovement> movements(@PathVariable String sku, @RequestParam(defaultValue = "0") @PositiveOrZero long after,
			@RequestParam(defaultValue = "100") @Min(1) @Max(MAX_PAGE_SIZE) int limit) {
		return inventory.movements(sku, after, limit);
	}

	@PostMapping
	ResponseEntity<StockLevel> register(@Valid @RequestBody NewProduct body) {
		var level = inventory.registerProduct(body.sku(), body.name(), body.quantity(), body.reorderPoint());
		return ResponseEntity.created(URI.create("/api/inventory/" + level.sku())).body(level);
	}

	@PostMapping("/{sku}/restock")
	StockLevel restock(@PathVariable String sku, @Valid @RequestBody Restock body) {
		return inventory.restock(sku, body.quantity());
	}

	@PutMapping("/{sku}/reorder-point")
	StockLevel changeReorderPoint(@PathVariable String sku, @Valid @RequestBody ReorderPoint body) {
		return inventory.changeReorderPoint(sku, body.reorderPoint());
	}
}
