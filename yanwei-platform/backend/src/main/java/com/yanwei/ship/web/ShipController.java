package com.yanwei.ship.web;

import com.yanwei.platform.common.ApiResult;
import com.yanwei.ship.service.ShipService;
import com.yanwei.ship.web.dto.BoardView;
import com.yanwei.ship.web.dto.DelayReq;
import com.yanwei.ship.web.dto.DueBoardView;
import com.yanwei.ship.web.dto.FitView;
import com.yanwei.ship.web.dto.IdListReq;
import com.yanwei.ship.web.dto.NoteView;
import com.yanwei.ship.web.dto.PickLineView;
import com.yanwei.ship.web.dto.RecordView;
import com.yanwei.ship.web.dto.ReportBoardView;
import com.yanwei.ship.web.dto.ReportView;
import com.yanwei.ship.web.dto.SaveNoteReq;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @ClassName ShipController
 * @Description 发货。路径挂在 /api/ship，旁挂时整段切走
 */
@RestController
@RequestMapping("/api/ship")
public class ShipController {

    private final ShipService shipService;

    public ShipController(ShipService shipService) {
        this.shipService = shipService;
    }

    @GetMapping("/draft")
    public ApiResult<NoteView> draft() {
        return ApiResult.ok(shipService.draft());
    }

    @PutMapping("/draft")
    public ApiResult<NoteView> save(@RequestBody SaveNoteReq req) {
        return ApiResult.ok(shipService.save(req));
    }

    @PostMapping("/draft/lines")
    public ApiResult<NoteView> addLines(@RequestBody IdListReq req) {
        return ApiResult.ok(shipService.addLines(req == null ? List.of() : req.getIds()));
    }

    @DeleteMapping("/draft/lines/{id}")
    public ApiResult<NoteView> removeLine(@PathVariable Long id) {
        return ApiResult.ok(shipService.removeLine(id));
    }

    @GetMapping("/pick-lines")
    public ApiResult<List<PickLineView>> pick(
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String cust) {
        return ApiResult.ok(shipService.pickLines(kw, cust));
    }

    @PostMapping("/draft/fit")
    public ApiResult<FitView> fit() {
        return ApiResult.ok(shipService.fit());
    }

    @PostMapping("/draft/reports")
    public ApiResult<NoteView> genDraftReports() {
        return ApiResult.ok(shipService.genDraftReports());
    }

    @PutMapping("/draft/confirm")
    public ApiResult<NoteView> confirm() {
        return ApiResult.ok(shipService.confirm());
    }

    @GetMapping("/reports")
    public ApiResult<ReportBoardView> reports(
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String cust,
            @RequestParam(required = false) String status) {
        return ApiResult.ok(shipService.reports(kw, cust, status));
    }

    @GetMapping("/reports/{id}")
    public ApiResult<ReportView> oneReport(@PathVariable Long id) {
        return ApiResult.ok(shipService.getReport(id));
    }

    @PostMapping("/reports/generate")
    public ApiResult<ReportBoardView> generate(@RequestBody(required = false) IdListReq req) {
        return ApiResult.ok(shipService.generate(req == null ? List.of() : req.getIds()));
    }

    @PutMapping("/reports/{id}/reprint")
    public ApiResult<ReportView> reprint(@PathVariable Long id) {
        return ApiResult.ok(shipService.reprint(id));
    }

    @GetMapping("/records")
    public ApiResult<List<RecordView>> records(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String cust,
            @RequestParam(required = false) String rpt) {
        return ApiResult.ok(shipService.records(from, to, kw, cust, rpt));
    }

    @GetMapping("/board")
    public ApiResult<BoardView> board(@RequestParam(required = false) String day) {
        return ApiResult.ok(shipService.board(day));
    }

    @GetMapping("/due")
    public ApiResult<DueBoardView> due(
            @RequestParam(required = false) String tab,
            @RequestParam(required = false) String cust,
            @RequestParam(required = false) String kw,
            @RequestParam(required = false) String day) {
        return ApiResult.ok(shipService.due(tab, cust, kw, day));
    }

    @PutMapping("/due/{lineId}")
    public ApiResult<DueBoardView> delay(@PathVariable Long lineId, @RequestBody DelayReq req) {
        return ApiResult.ok(shipService.delay(lineId, req));
    }
}
