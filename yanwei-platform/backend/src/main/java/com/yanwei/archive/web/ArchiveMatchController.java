package com.yanwei.archive.web;

import com.yanwei.archive.service.MatchService;
import com.yanwei.archive.web.dto.MatchBoardView;
import com.yanwei.archive.web.dto.MatchPackView;
import com.yanwei.archive.web.dto.MatchResolveView;
import com.yanwei.archive.web.dto.MatchRuleView;
import com.yanwei.archive.web.dto.MatchRulesReq;
import com.yanwei.platform.common.ApiResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * @ClassName ArchiveMatchController
 * @Description 图纸匹配规则。路径挂在 /api/archive/match
 */
@RestController
@RequestMapping("/api/archive/match")
public class ArchiveMatchController {

    private final MatchService matchService;

    public ArchiveMatchController(MatchService matchService) {
        this.matchService = matchService;
    }

    @GetMapping
    public ApiResult<MatchBoardView> board() {
        return ApiResult.ok(matchService.board());
    }

    @GetMapping("/resolve")
    public ApiResult<MatchResolveView> resolve(
            @RequestParam String dwg,
            @RequestParam(required = false) String material) {
        return ApiResult.ok(matchService.resolve(dwg, material));
    }

    @GetMapping("/packs")
    public ApiResult<MatchPackView> packs(@RequestParam(required = false) String kw) {
        return ApiResult.ok(matchService.packs(kw));
    }

    @PutMapping("/rules")
    public ApiResult<MatchBoardView> save(@RequestBody MatchRulesReq req) {
        return ApiResult.ok(matchService.save(req == null ? null : req.getRules()));
    }

    @PostMapping("/rules")
    public ApiResult<MatchBoardView> add(@RequestBody MatchRuleView row) {
        try {
            return ApiResult.ok(matchService.add(row));
        } catch (IllegalArgumentException e) {
            return ApiResult.fail(e.getMessage());
        }
    }

    @PutMapping("/rules/{id}")
    public ApiResult<MatchBoardView> update(@PathVariable Long id, @RequestBody MatchRuleView row) {
        try {
            return ApiResult.ok(matchService.update(id, row));
        } catch (IllegalArgumentException e) {
            return ApiResult.fail(e.getMessage());
        }
    }

    @DeleteMapping("/rules/{id}")
    public ApiResult<MatchBoardView> remove(@PathVariable Long id) {
        return ApiResult.ok(matchService.remove(id));
    }
}
