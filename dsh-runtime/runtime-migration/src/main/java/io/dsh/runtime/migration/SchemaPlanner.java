package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.contract.SchemaModel.*;
import io.dsh.runtime.persistence.DataRules;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static io.dsh.runtime.persistence.DataRules.detail;

/**
 * Pure migration planning: compares the catalog with the complete desired state and returns ordered operations,
 * their categories and the next catalog. Deterministic for a given plan id, so apply can recompute the plan and
 * retries produce identical physical names. Each entity's table in the application schema has the entity's name.
 */
final class SchemaPlanner {
    private static final int MAX_ENTITIES = 128;

    record IndexState(String name, List<String> fields, boolean unique) {}
    record DeprecatedFieldState(Field field, int since) {}
    record EntityState(UUID id, String table, Definition definition, boolean deprecated, Integer deprecatedSince,
                       List<IndexState> indexes, List<DeprecatedFieldState> deprecatedFields) {}
    record Current(int version, List<EntityState> entities) {}
    record Result(List<Op> ops, List<EntityState> entities) {
        List<Step> steps() { return ops.stream().map(Op::step).toList(); }
    }

    sealed interface Op permits CreateEntity, RenameEntity, RestoreEntity, DeprecateEntity, PurgeEntity,
            AddField, RenameField, RestoreField, DeprecateField, PurgeField, SetRequired, SetUnique, WidenType, EnumOptions, ChangeAccess,
            Relabel, AddIndex, DropIndex {
        Step step();
    }
    record CreateEntity(Definition definition, UUID id, String table) implements Op {
        public Step step() { return new Step(Category.SAFE, "create_entity", definition.name(), null, definition.fields().size() + " 个字段", null); }
    }
    /** Renames the entity and its table ({@code fromTable} to {@code to}). */
    record RenameEntity(String from, String to, UUID id, String fromTable) implements Op {
        public Step step() { return new Step(Category.APPROVAL, "rename_entity", to, null, "由 " + from + " 重命名，表随之改名，数据保留", null); }
    }
    record RestoreEntity(String name) implements Op {
        public Step step() { return new Step(Category.SAFE, "restore_entity", name, null, "恢复已废弃实体及其数据", null); }
    }
    record DeprecateEntity(String name) implements Op {
        public Step step() { return new Step(Category.APPROVAL, "deprecate_entity", name, null, "不再可读写，数据保留，可用 purge 在之后的版本中物理删除", null); }
    }
    record PurgeEntity(String name, UUID id, String table) implements Op {
        public Step step() { return new Step(Category.APPROVAL, "purge_entity", name, null, "物理删除表及其全部数据", null); }
    }
    record AddField(String entity, Field field) implements Op {
        public Step step() {
            return new Step(field.required() ? Category.DATA_CHECK : Category.SAFE, "add_field", entity, field.name(),
                    field.type() + (field.required() ? "，必填：要求表中没有数据" : ""), null);
        }
    }
    record RenameField(String entity, String from, String to) implements Op {
        public Step step() { return new Step(Category.APPROVAL, "rename_field", entity, to, "由 " + from + " 重命名，数据保留", null); }
    }
    record RestoreField(String entity, Field field) implements Op {
        public Step step() { return new Step(Category.SAFE, "restore_field", entity, field.name(), "恢复已废弃字段及其数据", null); }
    }
    record DeprecateField(String entity, Field field) implements Op {
        public Step step() { return new Step(Category.APPROVAL, "deprecate_field", entity, field.name(), "不再可读写，数据保留", null); }
    }
    record PurgeField(String entity, String field) implements Op {
        public Step step() { return new Step(Category.APPROVAL, "purge_field", entity, field, "物理删除列及其数据", null); }
    }
    record SetRequired(String entity, String field, boolean required) implements Op {
        public Step step() { return new Step(required ? Category.DATA_CHECK : Category.SAFE, required ? "set_required" : "drop_required", entity, field,
                required ? "要求现有行没有空值" : null, null); }
    }
    record SetUnique(String entity, String field, boolean unique) implements Op {
        public Step step() { return new Step(unique ? Category.DATA_CHECK : Category.SAFE, unique ? "add_unique" : "drop_unique", entity, field,
                unique ? "要求现有值不重复" : null, null); }
    }
    record WidenType(String entity, Field field, Kind from) implements Op {
        public Step step() { return new Step(from == Kind.INTEGER ? Category.DATA_CHECK : Category.SAFE, "widen_type", entity, field.name(),
                from + " → " + field.type(), null); }
    }
    record EnumOptions(String entity, Field field, List<String> added, List<String> removed) implements Op {
        public Step step() {
            return new Step(removed.isEmpty() ? Category.SAFE : Category.APPROVAL, "enum_options", entity, field.name(),
                    (added.isEmpty() ? "" : "新增 " + String.join(", ", added)) + (added.isEmpty() || removed.isEmpty() ? "" : "；")
                            + (removed.isEmpty() ? "" : "删除 " + String.join(", ", removed) + "（要求没有行在使用）"), null);
        }
    }
    record ChangeAccess(String entity, String field, String detail) implements Op {
        public Step step() { return new Step(Category.SAFE, "change_access", entity, field, detail, null); }
    }
    record Relabel(String entity, String field) implements Op {
        public Step step() { return new Step(Category.SAFE, "relabel", entity, field, "显示名或选项名变更", null); }
    }
    record AddIndex(String entity, IndexState index) implements Op {
        public Step step() { return new Step(index.unique() ? Category.DATA_CHECK : Category.SAFE, index.unique() ? "add_unique_index" : "add_index",
                entity, String.join(",", index.fields()), index.unique() ? "要求现有值组合不重复" : null, null); }
    }
    record DropIndex(String entity, IndexState index) implements Op {
        public Step step() { return new Step(Category.SAFE, "drop_index", entity, String.join(",", index.fields()), null, null); }
    }
    private SchemaPlanner() {}

    static Result plan(Current current, PlanRequest request, UUID planId) {
        if (request == null) throw invalid("请求体为空", "body", null, null);
        var targets = new ArrayList<Definition>();
        var names = new LinkedHashSet<String>();
        var requested = request.entities() == null ? List.<Definition>of() : request.entities();
        if (requested.size() > MAX_ENTITIES) throw invalid("最多 " + MAX_ENTITIES + " 个实体", "entities", null, null);
        for (int i = 0; i < requested.size(); i++) {
            var d = DataRules.definition(requested.get(i));
            if (!names.add(d.name())) throw invalid("实体 " + d.name() + " 重复", "entities[" + i + "]", d.name(), null);
            targets.add(d);
        }
        var byName = new LinkedHashMap<String, EntityState>();
        for (var e : current.entities()) byName.put(e.definition().name(), e);
        int next = current.version() + 1;
        // Map each target to its current entity: explicit rename, same name (active or deprecated), or new.
        var source = new LinkedHashMap<String, EntityState>();
        var consumed = new HashSet<String>();
        for (var t : targets) {
            EntityState src;
            String from = t.renamedFrom() != null && !t.renamedFrom().equals(t.name()) ? t.renamedFrom() : null;
            // An already applied rename left in the desired state is idempotent.
            if (from != null && !byName.containsKey(from) && byName.containsKey(t.name())) from = null;
            if (from != null) {
                src = byName.get(from);
                if (src == null || src.deprecated()) throw invalid("实体 " + t.name() + " 的 renamedFrom 指向不存在的实体 " + from, "entities." + t.name() + ".renamedFrom", t.name(), null);
                var holder = byName.get(t.name());
                if (holder != null && !targetsRenamedAway(targets, holder.definition().name()))
                    throw invalid("名称 " + t.name() + " 已被现有实体使用", "entities." + t.name(), t.name(), null);
            } else src = byName.get(t.name());
            if (src != null && !consumed.add(src.definition().name()))
                throw invalid("实体 " + src.definition().name() + " 被多个目标实体引用", "entities." + t.name(), t.name(), null);
            if (src != null) source.put(t.name(), src);
        }
        for (var t : targets) for (var f : t.fields()) if (f.type() == Kind.REF && !names.contains(f.target()))
            throw invalid("字段 " + f.name() + " 引用了不存在的实体 " + f.target(), "entities." + t.name() + ".fields." + f.name() + ".target", t.name(), f.name());

        var entityRenames = new HashMap<String, String>();
        source.forEach((name, src) -> { if (!src.definition().name().equals(name)) entityRenames.put(src.definition().name(), name); });
        var ops = new ArrayList<Op>();
        var nextEntities = new ArrayList<EntityState>();
        for (var t : targets) {
            var src = source.get(t.name());
            var stored = DataRules.stored(t);
            if (src == null) {
                UUID id = UUID.nameUUIDFromBytes((planId + "/" + t.name()).getBytes(StandardCharsets.UTF_8));
                String table = t.name();
                ops.add(new CreateEntity(stored, id, table));
                var indexes = new ArrayList<IndexState>();
                if (t.indexes() != null) for (var index : t.indexes()) {
                    var state = new IndexState(name("i", planId, table, index), index.fields(), Boolean.TRUE.equals(index.unique()));
                    indexes.add(state); ops.add(new AddIndex(t.name(), state));
                }
                nextEntities.add(new EntityState(id, table, stored, false, null, List.copyOf(indexes), List.of()));
                continue;
            }
            boolean renamed = !src.definition().name().equals(t.name());
            if (renamed) ops.add(new RenameEntity(src.definition().name(), t.name(), src.id(), src.table()));
            if (src.deprecated()) ops.add(new RestoreEntity(t.name()));
            var deprecated = new ArrayList<>(src.deprecatedFields());
            var renames = fields(ops, t, src, deprecated, next, entityRenames);
            if (!Objects.equals(src.definition().label(), stored.label())) ops.add(new Relabel(t.name(), null));
            var indexes = indexes(ops, t, src, renames, planId);
            nextEntities.add(new EntityState(src.id(), renamed ? t.name() : src.table(), stored, false, null, indexes, List.copyOf(deprecated)));
        }
        for (var e : current.entities()) {
            if (consumed.contains(e.definition().name())) continue;
            if (!e.deprecated()) {
                ops.add(new DeprecateEntity(e.definition().name()));
                nextEntities.add(new EntityState(e.id(), e.table(), e.definition(), true, next, e.indexes(), e.deprecatedFields()));
            } else nextEntities.add(e);
        }
        if (!entityRenames.isEmpty()) for (int i = 0; i < nextEntities.size(); i++) nextEntities.set(i, retarget(nextEntities.get(i), entityRenames));
        purge(ops, request.purge(), nextEntities, current);
        return new Result(List.copyOf(ops), List.copyOf(nextEntities));
    }

    /** REF targets of kept definitions and deprecated fields follow entity renames; foreign keys follow the renamed table. */
    private static EntityState retarget(EntityState e, Map<String, String> renames) {
        var fields = e.definition().fields().stream().map(f -> retarget(f, renames)).toList();
        var deprecated = e.deprecatedFields().stream().map(d -> new DeprecatedFieldState(retarget(d.field(), renames), d.since())).toList();
        var d = e.definition();
        return new EntityState(e.id(), e.table(), new Definition(d.name(), fields, d.label(), d.indexes(), null),
                e.deprecated(), e.deprecatedSince(), e.indexes(), deprecated);
    }
    private static Field retarget(Field f, Map<String, String> renames) {
        if (f.type() != Kind.REF || !renames.containsKey(f.target())) return f;
        return new Field(f.name(), f.type(), f.required(), f.readable(), f.writable(), f.unique(), f.label(), f.options(), renames.get(f.target()), null);
    }

    private static boolean targetsRenamedAway(List<Definition> targets, String name) {
        return targets.stream().anyMatch(t -> name.equals(t.renamedFrom()) && !name.equals(t.name()));
    }

    /** Field diff for one mapped entity; returns old→new names of renamed fields. */
    private static Map<String, String> fields(List<Op> ops, Definition t, EntityState src, List<DeprecatedFieldState> deprecated, int next,
                                              Map<String, String> entityRenames) {
        String entity = t.name();
        var currentFields = new LinkedHashMap<String, Field>();
        for (var f : src.definition().fields()) currentFields.put(f.name(), f);
        var deprecatedByName = new LinkedHashMap<String, DeprecatedFieldState>();
        for (var d : deprecated) deprecatedByName.put(d.field().name(), d);
        var renamedAway = new HashSet<String>();
        for (var f : t.fields()) if (f.renamedFrom() != null && !f.renamedFrom().equals(f.name()) && currentFields.containsKey(f.renamedFrom()))
            renamedAway.add(f.renamedFrom());
        var renames = new LinkedHashMap<String, String>();
        var mapped = new HashSet<String>();
        for (var f : t.fields()) {
            String path = "entities." + entity + ".fields." + f.name();
            String from = f.renamedFrom() != null && !f.renamedFrom().equals(f.name()) ? f.renamedFrom() : null;
            if (from != null && !currentFields.containsKey(from) && currentFields.containsKey(f.name())) from = null;
            if (from != null) {
                if (!currentFields.containsKey(from)) throw invalid("字段 " + f.name() + " 的 renamedFrom 指向不存在的字段 " + from, path + ".renamedFrom", entity, f.name());
                if ((currentFields.containsKey(f.name()) && !renamedAway.contains(f.name())) || deprecatedByName.containsKey(f.name()))
                    throw invalid("字段名 " + f.name() + " 已被现有或已废弃字段使用", path, entity, f.name());
                if (!mapped.add(from)) throw invalid("字段 " + from + " 被重命名了多次", path, entity, f.name());
                ops.add(new RenameField(entity, from, f.name()));
                renames.put(from, f.name());
                diff(ops, entity, retarget(currentFields.get(from), entityRenames), f);
            } else if (currentFields.containsKey(f.name()) && !renamedAway.contains(f.name())) {
                mapped.add(f.name());
                diff(ops, entity, retarget(currentFields.get(f.name()), entityRenames), f);
            } else if (deprecatedByName.containsKey(f.name())) {
                var old = retarget(deprecatedByName.remove(f.name()).field(), entityRenames);
                deprecated.removeIf(d -> d.field().name().equals(f.name()));
                // Deprecation dropped NOT NULL; the restored column starts nullable.
                var restored = new Field(old.name(), old.type(), false, old.readable(), old.writable(), old.unique(), old.label(), old.options(), old.target(), null);
                if (restored.type() != f.type() && !widenable(restored.type(), f.type()))
                    throw invalid("字段 " + f.name() + " 与已废弃字段同名但类型不同；换一个名字，或先 purge " + entity + "." + f.name(), path, entity, f.name());
                ops.add(new RestoreField(entity, restored));
                diff(ops, entity, restored, f);
            } else ops.add(new AddField(entity, stored(f)));
        }
        for (var c : currentFields.values()) if (!mapped.contains(c.name())) {
            ops.add(new DeprecateField(entity, c));
            deprecated.add(new DeprecatedFieldState(c, next));
        }
        return renames;
    }

    private static void diff(List<Op> ops, String entity, Field from, Field to) {
        String path = "entities." + entity + ".fields." + to.name();
        if (from.type() != to.type()) {
            if (!widenable(from.type(), to.type()))
                throw invalid("字段 " + to.name() + " 不支持从 " + from.type() + " 改为 " + to.type() + "（只支持 INTEGER→DECIMAL、ENUM→TEXT）",
                        path + ".type", entity, to.name());
            ops.add(new WidenType(entity, stored(to), from.type()));
        }
        if (from.type() == Kind.REF && to.type() == Kind.REF && !from.target().equals(to.target()))
            throw invalid("字段 " + to.name() + " 不能改变 REF 目标；新建字段并迁移数据", path + ".target", entity, to.name());
        if (from.type() == Kind.ENUM && to.type() == Kind.ENUM) {
            var before = from.options().stream().map(Option::value).toList();
            var after = to.options().stream().map(Option::value).toList();
            var added = after.stream().filter(v -> !before.contains(v)).toList();
            var removed = before.stream().filter(v -> !after.contains(v)).toList();
            if (!added.isEmpty() || !removed.isEmpty()) ops.add(new EnumOptions(entity, stored(to), added, removed));
            else if (!from.options().equals(to.options())) ops.add(new Relabel(entity, to.name()));
        }
        if (!Objects.equals(from.required(), to.required())) ops.add(new SetRequired(entity, to.name(), to.required()));
        if (!Objects.equals(from.unique(), to.unique())) ops.add(new SetUnique(entity, to.name(), to.unique()));
        if (!Objects.equals(from.readable(), to.readable()) || !Objects.equals(from.writable(), to.writable()))
            ops.add(new ChangeAccess(entity, to.name(), "readable=" + to.readable() + ", writable=" + to.writable()));
        if (!Objects.equals(from.label(), to.label())) ops.add(new Relabel(entity, to.name()));
    }

    private static List<IndexState> indexes(List<Op> ops, Definition t, EntityState src, Map<String, String> renames, UUID planId) {
        var wanted = new ArrayList<Index>(t.indexes() == null ? List.of() : t.indexes());
        var result = new ArrayList<IndexState>();
        for (var existing : src.indexes()) {
            var fields = existing.fields().stream().map(f -> renames.getOrDefault(f, f)).toList();
            var renamed = new IndexState(existing.name(), fields, existing.unique());
            var match = wanted.stream().filter(w -> w.fields().equals(fields) && Boolean.TRUE.equals(w.unique()) == existing.unique()).findFirst();
            if (match.isPresent()) { wanted.remove(match.get()); result.add(renamed); }
            else ops.add(new DropIndex(t.name(), renamed));
        }
        for (var w : wanted) {
            var state = new IndexState(name("i", planId, src.table(), w), w.fields(), Boolean.TRUE.equals(w.unique()));
            ops.add(new AddIndex(t.name(), state));
            result.add(state);
        }
        return List.copyOf(result);
    }

    private static void purge(List<Op> ops, List<String> purge, List<EntityState> entities, Current current) {
        if (purge == null) return;
        var previouslyDeprecated = new HashSet<String>();
        for (var e : current.entities()) if (e.deprecated()) previouslyDeprecated.add(e.definition().name());
        for (String item : purge) {
            if (item == null || !item.matches("[a-z][a-z0-9_]{0,47}(\\.[a-z][a-z0-9_]{0,47})?"))
                throw invalid("purge 项格式为 实体 或 实体.字段", "purge", null, null);
            String[] parts = item.split("\\.");
            int index = indexOf(entities, parts[0]);
            if (index < 0) throw invalid("purge 的实体 " + parts[0] + " 不存在", "purge", parts[0], null);
            var e = entities.get(index);
            if (parts.length == 1) {
                if (!e.deprecated() || !previouslyDeprecated.contains(parts[0]))
                    throw invalid("只能 purge 在之前版本中已废弃的实体：" + parts[0], "purge", parts[0], null);
                for (var other : entities) {
                    if (other == e) continue;
                    boolean referenced = other.definition().fields().stream().anyMatch(f -> f.type() == Kind.REF && parts[0].equals(f.target()))
                            || other.deprecatedFields().stream().anyMatch(d -> d.field().type() == Kind.REF && parts[0].equals(d.field().target()));
                    if (referenced) throw invalid("实体 " + parts[0] + " 仍被 " + other.definition().name() + " 引用，先 purge 引用它的字段", "purge", parts[0], null);
                }
                ops.add(new PurgeEntity(parts[0], e.id(), e.table()));
                entities.remove(index);
            } else {
                var deprecatedField = e.deprecatedFields().stream().filter(d -> d.field().name().equals(parts[1])).findFirst();
                boolean earlier = current.entities().stream().filter(c -> c.id().equals(e.id())).flatMap(c -> c.deprecatedFields().stream())
                        .anyMatch(d -> d.field().name().equals(parts[1]));
                if (deprecatedField.isEmpty() || !earlier)
                    throw invalid("只能 purge 在之前版本中已废弃的字段：" + item, "purge", parts[0], parts[1]);
                ops.add(new PurgeField(parts[0], parts[1]));
                var remaining = e.deprecatedFields().stream().filter(d -> !d.field().name().equals(parts[1])).toList();
                entities.set(index, new EntityState(e.id(), e.table(), e.definition(), e.deprecated(), e.deprecatedSince(), e.indexes(), remaining));
            }
        }
    }

    static boolean widenable(Kind from, Kind to) { return (from == Kind.INTEGER && to == Kind.DECIMAL) || (from == Kind.ENUM && to == Kind.TEXT); }
    private static Field stored(Field f) {
        return new Field(f.name(), f.type(), f.required(), f.readable(), f.writable(), f.unique(), f.label(), f.options(), f.target(), null);
    }
    private static int indexOf(List<EntityState> entities, String name) {
        for (int i = 0; i < entities.size(); i++) if (entities.get(i).definition().name().equals(name)) return i;
        return -1;
    }
    /** Deterministic physical object name, unique per plan, table and purpose. */
    static String name(String kind, UUID planId, String table, Object detail) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((planId + "/" + table + "/" + kind + "/" + detail).getBytes(StandardCharsets.UTF_8));
            return kind + "_" + HexFormat.of().formatHex(digest).substring(0, 28);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    static PlatformException invalid(String message, String path, String entity, String field) {
        return new PlatformException(ErrorCode.VALIDATION_ERROR, message, detail("path", path, "entity", entity, "field", field, "rule", "schema"));
    }
}
