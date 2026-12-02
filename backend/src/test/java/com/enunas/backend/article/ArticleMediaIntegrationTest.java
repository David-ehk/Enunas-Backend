package com.enunas.backend.article;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.media.storage.MediaPurpose;
import com.enunas.backend.media.storage.MediaStorageService;
import com.enunas.backend.media.storage.MediaUrlResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArticleMediaIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean MediaStorageService mediaStorageService;
    @Autowired MediaUrlResolver mediaUrlResolver;

    private String adminToken;
    private long articleId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM articles");
        seedAdmin();
        adminToken = login("admin@it.local", "Admin123!");
        articleId = ((Number) call(HttpMethod.POST, "/admin/articles", Map.of("title", "Bilder")).getBody().get("id")).longValue();
    }

    private ResponseEntity<Map<String, Object>> call(HttpMethod method, String url, Object body) {
        HttpHeaders h = auth(adminToken);
        h.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(url, method, new HttpEntity<>(body, h), new ParameterizedTypeReference<>() {});
    }

    private void stubPresign(MediaPurpose purpose, String key) {
        when(mediaStorageService.presignUpload(eq(purpose), eq(articleId), eq("image/webp"), eq(1000L)))
                .thenReturn(new MediaStorageService.PresignedUpload(key, "https://s3.example/put", Instant.now(),
                        Map.of("Content-Type", "image/webp")));
    }

    @Test
    void presign_cover_usesArticleCoverPurpose() {
        stubPresign(MediaPurpose.ARTICLE_COVER, "articles/" + articleId + "/cover/a.webp");

        var resp = call(HttpMethod.POST, "/admin/articles/" + articleId + "/media/upload-url",
                Map.of("kind", "COVER", "contentType", "image/webp", "contentLength", 1000));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("key")).isEqualTo("articles/" + articleId + "/cover/a.webp");
    }

    @Test
    void presign_image_usesArticleImagePurpose() {
        stubPresign(MediaPurpose.ARTICLE_IMAGE, "articles/" + articleId + "/images/a.webp");

        var resp = call(HttpMethod.POST, "/admin/articles/" + articleId + "/media/upload-url",
                Map.of("kind", "IMAGE", "contentType", "image/webp", "contentLength", 1000));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("key")).isEqualTo("articles/" + articleId + "/images/a.webp");
    }

    @Test
    void presign_unknownArticle_404() {
        var resp = call(HttpMethod.POST, "/admin/articles/999999/media/upload-url",
                Map.of("kind", "COVER", "contentType", "image/webp", "contentLength", 1000));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void confirm_verifiesAgainstThisArticle() {
        String key = "articles/" + articleId + "/images/a.webp";

        var ok = call(HttpMethod.POST, "/admin/articles/" + articleId + "/media/confirm", Map.of("key", key));

        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(mediaStorageService).verifyUploaded(key, MediaPurpose.ARTICLE_IMAGE, articleId);
        assertThat(ok.getBody().get("url")).isEqualTo(mediaUrlResolver.resolve(key));

        String foreign = "articles/999/images/a.webp";
        doThrow(new SecurityException("wrong prefix")).when(mediaStorageService)
                .verifyUploaded(eq(foreign), any(), eq(articleId));
        var rejected = call(HttpMethod.POST, "/admin/articles/" + articleId + "/media/confirm", Map.of("key", foreign));

        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void put_coverKey_verifiedAndOldCoverDeleted() {
        String k1 = "articles/" + articleId + "/cover/one.webp";
        String k2 = "articles/" + articleId + "/cover/two.webp";

        call(HttpMethod.PUT, "/admin/articles/" + articleId, Map.of("title", "Bilder", "coverStorageKey", k1));
        verify(mediaStorageService).verifyUploaded(k1, MediaPurpose.ARTICLE_COVER, articleId);

        var second = call(HttpMethod.PUT, "/admin/articles/" + articleId, Map.of("title", "Bilder", "coverStorageKey", k2));

        verify(mediaStorageService).verifyUploaded(k2, MediaPurpose.ARTICLE_COVER, articleId);
        verify(mediaStorageService).deleteAfterCommit(k1);
        assertThat(second.getBody().get("coverUrl")).isEqualTo(mediaUrlResolver.resolve(k2));
    }

    @Test
    void deleteArticle_deletesCover() {
        String key = "articles/" + articleId + "/cover/one.webp";
        call(HttpMethod.PUT, "/admin/articles/" + articleId, Map.of("title", "Bilder", "coverStorageKey", key));

        call(HttpMethod.DELETE, "/admin/articles/" + articleId, null);

        verify(mediaStorageService).deleteAfterCommit(key);
    }
}
