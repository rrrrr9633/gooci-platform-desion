package com.yanwei.platform.mod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 总线本身。只做点名分发，不进各包库表。
 */
@Service
public class ModService {

    private final Map<String, ModPackBridge> packs = new LinkedHashMap<>();

    public ModService(List<ModPackBridge> bridges) {
        for (ModPackBridge bridge : bridges) {
            packs.put(bridge.pack(), bridge);
        }
    }

    public ModManifestView manifest(String pack) {
        List<ModPackView> views = new ArrayList<>();
        for (ModPackBridge bridge : packs.values()) {
            if (pack != null && !pack.isBlank() && !pack.equals(bridge.pack())) continue;
            views.add(toView(bridge));
        }
        return new ModManifestView(ModProtocol.V1, ModProtocol.SYSTEM, views);
    }

    public ModInvokeView invoke(ModInvokeReq req) {
        if (req == null || req.getPack() == null || req.getPack().isBlank()) {
            throw new IllegalArgumentException("缺少 pack");
        }
        if (req.getOp() == null || req.getOp().isBlank()) {
            throw new IllegalArgumentException("缺少 op");
        }
        ModPackBridge bridge = packs.get(req.getPack().trim());
        if (bridge == null) throw new IllegalArgumentException("未知业务包 " + req.getPack());
        for (ModOp op : bridge.ops()) {
            if (op.def().name().equals(req.getOp().trim())) {
                return new ModInvokeView(bridge.pack(), op.def().name(), op.run().apply(ModArgs.of(req.getArgs())));
            }
        }
        throw new IllegalArgumentException("业务包 " + req.getPack() + " 没有 " + req.getOp());
    }

    private ModPackView toView(ModPackBridge bridge) {
        List<ModOpDef> ops = new ArrayList<>();
        for (ModOp op : bridge.ops()) ops.add(op.def());
        return new ModPackView(bridge.pack(), bridge.appCode(), bridge.name(), bridge.entry(), ops);
    }
}
