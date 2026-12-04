package dev.stockflow;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** The app has no UI yet, so the root URL opens the interactive API docs. */
@Controller
class HomeController {

	@GetMapping("/")
	String home() {
		return "redirect:/swagger-ui.html";
	}
}
