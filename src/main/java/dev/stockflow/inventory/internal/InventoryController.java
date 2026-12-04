package dev.stockflow.inventory.internal;

import java.net.URI;
import java.util.List;

import dev.stockflow.inventory.Inventory;
import dev.stockflow.inventory.StockLevel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inventory")
class InventoryController {

	private final Inventory inventory;

	InventoryController(Inventory inventory) {
		this.inventory = inventory;
	}

	record NewProduct(@NotBlank String sku, @NotBlank String name, @Min(0) int quantity) {
	}

	record Restock(@Positive int quantity) {
	}

	@GetMapping
	List<StockLevel> all() {
		return inventory.levels();
	}

	@GetMapping("/{sku}")
	ResponseEntity<StockLevel> one(@PathVariable String sku) {
		return ResponseEntity.of(inventory.level(sku));
	}

	@PostMapping
	ResponseEntity<StockLevel> register(@Valid @RequestBody NewProduct body) {
		var level = inventory.registerProduct(body.sku(), body.name(), body.quantity());
		return ResponseEntity.created(URI.create("/api/inventory/" + level.sku())).body(level);
	}

	@PostMapping("/{sku}/restock")
	StockLevel restock(@PathVariable String sku, @Valid @RequestBody Restock body) {
		return inventory.restock(sku, body.quantity());
	}
}
