package com.gooci.console.service;

import com.gooci.console.web.dto.BackflowOpsRequestCommand;
import com.gooci.console.web.dto.CreateCustomRequestCommand;
import com.gooci.console.web.dto.CustomRequestRowView;
import com.gooci.console.web.dto.OpsRequestBoardView;

import java.util.List;

/**
 * @ClassName CustomRequestService
 * @Description 定制需求：租户提出，运营台评估并转回流申请
 * @author GooCi
 * @date 2026-12-13
 */
public interface CustomRequestService {

    OpsRequestBoardView listOps();

    OpsRequestBoardView convertToBackflow(BackflowOpsRequestCommand command);

    List<CustomRequestRowView> listMine();

    List<CustomRequestRowView> submit(CreateCustomRequestCommand command);
}
