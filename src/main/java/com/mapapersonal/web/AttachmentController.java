package com.mapapersonal.web;

import com.mapapersonal.service.impl.AttachmentService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api")
public class AttachmentController {
    private final AttachmentService media;
    public AttachmentController(AttachmentService media) { this.media = media; }
    @GetMapping("/attachments/{id}")
    public ResponseEntity<FileSystemResource> content(Authentication auth, @PathVariable long id) {
        var content = media.content(auth.getName(), id);
        var view = content.view();
        var disposition = view.contentType().equals("application/pdf") ? ContentDisposition.attachment() : ContentDisposition.inline();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(view.contentType())).contentLength(view.size())
            .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(view.name(), StandardCharsets.UTF_8).build().toString())
            .header(HttpHeaders.CACHE_CONTROL, "no-store").header("X-Content-Type-Options", "nosniff")
            .header("Content-Security-Policy", "sandbox; default-src 'none'")
            .body(new FileSystemResource(content.path()));
    }
    @PostMapping(value="/places/{placeId}/visits/{visitId}/attachments", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void add(Authentication auth, @PathVariable long placeId, @PathVariable long visitId,
        @RequestPart(required=false) List<MultipartFile> photos, @RequestPart(required=false) List<MultipartFile> receipts) {
        if ((photos == null || photos.isEmpty()) && (receipts == null || receipts.isEmpty()))
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Selecciona al menos un archivo");
        media.add(auth.getName(), placeId, visitId, photos == null ? List.of() : photos, receipts == null ? List.of() : receipts);
    }
    @DeleteMapping("/places/{placeId}/visits/{visitId}/attachments/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(Authentication auth, @PathVariable long placeId, @PathVariable long visitId, @PathVariable long id) {
        media.delete(auth.getName(), placeId, visitId, id);
    }
}
