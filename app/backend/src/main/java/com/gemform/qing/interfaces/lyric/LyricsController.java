package com.gemform.qing.interfaces.lyric;

import com.gemform.qing.application.lyric.LyricsSearchService;
import com.gemform.qing.interfaces.common.ApiResultDTO;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 歌词搜索接口（薄控制器：接参 → 调应用服务 → 包装响应壳）。 */
@RestController
@RequestMapping("/api/lyrics")
public class LyricsController {

    private final LyricsSearchService lyricsSearchService;

    public LyricsController(LyricsSearchService lyricsSearchService) {
        this.lyricsSearchService = lyricsSearchService;
    }

    @GetMapping("/search")
    public ApiResultDTO<List<LyricsResultDTO>> search(
            @Valid @ModelAttribute LyricsSearchQueryDTO query) {
        List<LyricsResultDTO> results =
                lyricsSearchService.search(query.artist(), query.title(), query.limit()).stream()
                        .map(LyricsResultDTO::from)
                        .toList();
        return ApiResultDTO.success(results);
    }
}
