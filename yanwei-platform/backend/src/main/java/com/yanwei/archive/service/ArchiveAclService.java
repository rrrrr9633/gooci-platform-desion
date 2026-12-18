package com.yanwei.archive.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.yanwei.archive.domain.ArchiveGrant;
import com.yanwei.archive.domain.ArchiveMatrix;
import com.yanwei.archive.domain.ArchiveSetting;
import com.yanwei.archive.mapper.ArchiveGrantMapper;
import com.yanwei.archive.mapper.ArchiveMatrixMapper;
import com.yanwei.archive.mapper.ArchiveSettingMapper;
import com.yanwei.archive.web.dto.AclBoardView;
import com.yanwei.archive.web.dto.AclSaveReq;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @ClassName ArchiveAclService
 * @Description 存储方案、角色矩阵、专项授权。保存整表覆盖当前矩阵
 */
@Service
public class ArchiveAclService {

    private static final List<String> SECRETS = List.of("公开", "内部", "受控", "涉密");
    private static final List<String> ROLES = List.of(
            "管理层", "销售", "技术员", "技术主管", "计划", "生产/车间", "质量", "内勤/打印岗", "系统管理员");

    private final ArchiveMatrixMapper matrixMapper;
    private final ArchiveGrantMapper grantMapper;
    private final ArchiveSettingMapper settingMapper;

    public ArchiveAclService(ArchiveMatrixMapper matrixMapper, ArchiveGrantMapper grantMapper,
                             ArchiveSettingMapper settingMapper) {
        this.matrixMapper = matrixMapper;
        this.grantMapper = grantMapper;
        this.settingMapper = settingMapper;
    }

    public AclBoardView load() {
        AclBoardView board = new AclBoardView();
        ArchiveSetting store = settingMapper.selectById("store");
        board.setStore(store == null ? "cloud" : store.getSettingVal());
        board.setCurrentRole("技术员");
        board.setRoles(new ArrayList<>(ROLES));
        Map<String, List<List<Integer>>> matrix = new LinkedHashMap<>();
        for (String role : ROLES) {
            List<ArchiveMatrix> rows = matrixMapper.selectList(
                    new LambdaQueryWrapper<ArchiveMatrix>().eq(ArchiveMatrix::getRoleName, role));
            Map<String, ArchiveMatrix> bySecret = new LinkedHashMap<>();
            for (ArchiveMatrix row : rows) bySecret.put(row.getSecretLevel(), row);
            List<List<Integer>> grid = new ArrayList<>();
            for (String secret : SECRETS) {
                ArchiveMatrix cell = bySecret.get(secret);
                if (cell == null) {
                    grid.add(List.of(0, 0, 0, 0));
                } else {
                    grid.add(List.of(nz(cell.getCanView()), nz(cell.getCanDl()), nz(cell.getCanPrint()), nz(cell.getCanOut())));
                }
            }
            matrix.put(role, grid);
        }
        board.setMatrix(matrix);
        for (ArchiveGrant grant : grantMapper.selectList(null)) {
            AclBoardView.GrantView view = new AclBoardView.GrantView();
            view.setId(grant.getId());
            view.setTitle(grant.getTitle());
            view.setUserName(grant.getUserName());
            view.setScope(grant.getScope());
            view.setTag(grant.getTag());
            view.setTagKind(grant.getTagKind());
            board.getGrants().add(view);
        }
        return board;
    }

    @Transactional
    public AclBoardView save(AclSaveReq req) {
        if (req.getStore() != null) {
            ArchiveSetting store = new ArchiveSetting();
            store.setSettingKey("store");
            store.setSettingVal(req.getStore());
            if (settingMapper.selectById("store") == null) settingMapper.insert(store);
            else settingMapper.updateById(store);
        }
        if (req.getMatrix() != null) {
            matrixMapper.delete(new QueryWrapper<>());
            for (Map.Entry<String, List<List<Integer>>> e : req.getMatrix().entrySet()) {
                List<List<Integer>> grid = e.getValue();
                for (int i = 0; i < SECRETS.size() && i < grid.size(); i++) {
                    List<Integer> row = grid.get(i);
                    ArchiveMatrix cell = new ArchiveMatrix();
                    cell.setRoleName(e.getKey());
                    cell.setSecretLevel(SECRETS.get(i));
                    cell.setCanView(at(row, 0));
                    cell.setCanDl(at(row, 1));
                    cell.setCanPrint(at(row, 2));
                    cell.setCanOut(at(row, 3));
                    matrixMapper.insert(cell);
                }
            }
        }
        return load();
    }

    public AclBoardView addGrant() {
        ArchiveGrant grant = new ArchiveGrant();
        grant.setTitle("专项授权");
        grant.setUserName("李技术");
        grant.setScope("查看 · 至 2026-12-31");
        grant.setTag("新建");
        grant.setTagKind("blue");
        grantMapper.insert(grant);
        return load();
    }

    private static int nz(Integer n) {
        return n == null ? 0 : n;
    }

    private static int at(List<Integer> row, int i) {
        if (row == null || i >= row.size() || row.get(i) == null) return 0;
        return row.get(i) != 0 ? 1 : 0;
    }
}
