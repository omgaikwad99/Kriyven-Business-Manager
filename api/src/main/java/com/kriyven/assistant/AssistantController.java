package com.kriyven.assistant;

import com.kriyven.assistant.AssistantService.Answer;
import com.kriyven.business.TenantAccess;
import com.kriyven.shared.KriyvenProperties;
import com.kriyven.shared.RateLimiter;
import com.kriyven.voice.VoiceService;
import com.kriyven.voice.VoiceService.VoiceDraft;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/businesses/{businessId}/ai")
public class AssistantController {

    public record AskRequest(@NotBlank @Size(max = 500) String question, @Size(max = 5) String language) {
    }

    public record VoiceTextRequest(@NotBlank @Size(max = 500) String text, @Size(max = 5) String language) {
    }

    private final TenantAccess access;
    private final AssistantService assistant;
    private final VoiceService voice;
    private final RateLimiter rateLimiter;
    private final KriyvenProperties properties;

    public AssistantController(TenantAccess access, AssistantService assistant, VoiceService voice,
                               RateLimiter rateLimiter, KriyvenProperties properties) {
        this.access = access;
        this.assistant = assistant;
        this.voice = voice;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @PostMapping("/assistant")
    public Answer ask(@PathVariable UUID businessId, @Valid @RequestBody AskRequest r) {
        var ctx = access.require(businessId);
        rateLimiter.check("ai-business:" + businessId, properties.rateLimit().aiPerMinute());
        return assistant.ask(ctx, r.question(), r.language());
    }

    @PostMapping(path = "/voice", consumes = MediaType.APPLICATION_JSON_VALUE)
    public VoiceDraft voiceText(@PathVariable UUID businessId, @Valid @RequestBody VoiceTextRequest r) {
        var ctx = access.require(businessId);
        rateLimiter.check("ai-business:" + businessId, properties.rateLimit().aiPerMinute());
        return voice.fromText(ctx, r.text(), r.language());
    }

    @PostMapping(path = "/voice", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public VoiceDraft voiceAudio(@PathVariable UUID businessId, @RequestPart("audio") MultipartFile audio,
                                 @RequestParam(required = false) String language) throws IOException {
        var ctx = access.require(businessId);
        rateLimiter.check("ai-business:" + businessId, properties.rateLimit().aiPerMinute());
        return voice.fromAudio(ctx, audio.getBytes(), audio.getContentType(), language);
    }
}
