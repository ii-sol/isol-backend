package shinhan.server_common.domain.simulation.market;

import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class InstrumentLogoController {
    private final InstrumentLogoData logos;

    InstrumentLogoController(InstrumentLogoData logos) {
        this.logos = logos;
    }

    @GetMapping("/api/v2/market/instruments/{id}/logo")
    ResponseEntity<byte[]> logo(@PathVariable String id) {
        return logos.logo(id).map(image -> ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .contentLength(image.length)
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(image)).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
