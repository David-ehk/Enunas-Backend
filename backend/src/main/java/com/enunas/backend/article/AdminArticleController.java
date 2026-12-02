package com.enunas.backend.article;

import com.enunas.backend.article.dto.AdminArticleDto;
import com.enunas.backend.article.dto.ArticleMediaPresignDto;
import com.enunas.backend.article.dto.ArticleUpsertDto;
import com.enunas.backend.article.dto.ConfirmMediaDto;
import com.enunas.backend.article.dto.ConfirmedMediaDto;
import com.enunas.backend.media.dto.PresignUploadResponseDto;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/admin/articles")
@RequiredArgsConstructor
public class AdminArticleController {

    private final ArticleService articleService;

    @GetMapping
    public List<AdminArticleDto> list() {
        return articleService.listAdmin();
    }

    @GetMapping("/{id}")
    public AdminArticleDto get(@PathVariable long id) {
        return articleService.getAdmin(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AdminArticleDto create(@Valid @RequestBody ArticleUpsertDto dto) {
        return articleService.create(dto);
    }

    @PutMapping("/{id}")
    public AdminArticleDto update(@PathVariable long id, @Valid @RequestBody ArticleUpsertDto dto) {
        return articleService.update(id, dto);
    }

    @PostMapping("/{id}/publish")
    public AdminArticleDto publish(@PathVariable long id) {
        return articleService.publish(id);
    }

    @PostMapping("/{id}/unpublish")
    public AdminArticleDto unpublish(@PathVariable long id) {
        return articleService.unpublish(id);
    }

    @PostMapping("/{id}/media/upload-url")
    public PresignUploadResponseDto presign(@PathVariable long id, @Valid @RequestBody ArticleMediaPresignDto dto) {
        return articleService.presignMedia(id, dto);
    }

    @PostMapping("/{id}/media/confirm")
    public ConfirmedMediaDto confirm(@PathVariable long id, @Valid @RequestBody ConfirmMediaDto dto) {
        return articleService.confirmImage(id, dto.getKey());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        articleService.delete(id);
    }
}
