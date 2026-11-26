package ai.surgeone.altalm.bff.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.Map;

/**
 * An oversized upload, answered as JSON the SPA can show.
 *
 * <p>Advice rather than a handler on {@link RecordController} because the size check runs while the
 * multipart request is parsed — before any controller is chosen — so a controller-local
 * {@code @ExceptionHandler} never sees it. Nothing reached ALM; the body says so, and that it is the
 * BFF's limit, not ALM's.
 */
@RestControllerAdvice
public class UploadLimitAdvice {

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> tooLarge(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(Map.of("error", "too-large",
                        "detail", "The file is larger than Alt-ALM accepts (50 MB). Nothing was sent to ALM."));
    }
}
