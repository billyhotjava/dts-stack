package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.common.security.SecurityLevelCatalog.DataSecurityLevel;
import com.yuzhi.dts.common.security.SharingApproval;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataProduct;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataProductMember;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.service.SvcApi;
import com.yuzhi.dts.platform.repository.catalog.CatalogDataProductRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDataProductMemberRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogClassificationSnapshotRepository;
import com.yuzhi.dts.platform.service.security.DatasetSqlBuilder;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.repository.service.SvcApiRepository;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService;
import com.yuzhi.dts.platform.service.infra.dto.SchemaDiscoverDtos.SchemaDiscoverRequest;
import com.yuzhi.dts.platform.service.security.CatalogMaskingService;
import com.yuzhi.dts.platform.service.services.ApiCatalogService;
import com.yuzhi.dts.platform.service.services.dto.ApiFieldDto;
import com.yuzhi.dts.platform.service.services.dto.ApiServiceUpsertRequest;
import java.util.*;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Import(SharingApproval.class)
@Transactional
public class ProductSharingService {
    private final CatalogDataProductRepository products;
    private final CatalogDataProductMemberRepository members;
    private final CatalogAssetPortalService assets;
    private final CatalogDatasetRepository datasets;
    private final CatalogClassificationSnapshotRepository levels;
    private final InfraDataSourceRepository sources;
    private final DatasetSqlBuilder sqlBuilder;
    private final QueryGateway queries;
    private final JdbcCatalogSyncService discovery;
    private final CatalogMaskingService masking;
    private final SvcApiRepository apis;
    private final ApiCatalogService catalog;
    private final SharingApproval approval;
    private final AuditService audit;

    public ProductSharingService(CatalogDataProductRepository products, CatalogDataProductMemberRepository members,
            CatalogAssetPortalService assets, CatalogDatasetRepository datasets, CatalogClassificationSnapshotRepository levels,
            InfraDataSourceRepository sources, JdbcCatalogSyncService discovery, QueryGateway queries, DatasetSqlBuilder sqlBuilder, CatalogMaskingService masking,
            SvcApiRepository apis, ApiCatalogService catalog, SharingApproval approval, AuditService audit) {
        this.products = products;
        this.members = members;
        this.assets = assets;
        this.datasets = datasets;
        this.levels = levels;
        this.sources = sources;
        this.discovery = discovery;
        this.queries = queries;
        this.sqlBuilder = sqlBuilder;
        this.masking = masking;
        this.apis = apis;
        this.catalog = catalog;
        this.approval = approval;
        this.audit = audit;
    }

    public record Field(String name, String type, String classification, boolean sortable, boolean automatic) {}
    public record Check(UUID member, String memberName, String code, String reason, List<String> fields, String sortColumn) {}
    record PublicationChange(List<Check> members, List<String> removedApis, String classification) {}
    private record Plan(CatalogDataProductMember member, SvcApi api, ApiServiceUpsertRequest request, Check check) {}

    public List<Check> check(UUID id, String dept) {
        var product = products.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据产品不存在"));
        return plan(product, dept).stream().map(Plan::check).toList();
    }

    public List<Field> fields(UUID assetId, String dept) {
        return fields(dataset(assets.getAsset(assetId, dept).asset()));
    }

    private CatalogDataset dataset(CatalogAssetPortalService.AssetSummary asset) {
        if (asset.legacyDatasetId() == null) throw conflict("成员未关联可查询的数据集");
        return datasets.findById(asset.legacyDatasetId()).orElseThrow(() -> conflict("成员表不存在"));
    }

    private List<Field> fields(CatalogDataset dataset) {
        var source = (dataset.getSourceId() == null
            ? sources.findFirstByTypeIgnoreCaseAndStatusIgnoreCase("POSTGRESQL", "ACTIVE")
            : sources.findById(dataset.getSourceId()))
            .filter(candidate -> "ACTIVE".equalsIgnoreCase(candidate.getStatus()))
            .orElseThrow(() -> conflict("成员数据源不可用"));
        String table = dataset.getHiveTable() == null ? dataset.getName() : dataset.getHiveTable();
        String schema = dataset.getHiveDatabase();
        if (schema == null || table == null) throw conflict("成员缺少物理表或模式名");
        List<Field> columns;
        if ("POSTGRESQL".equalsIgnoreCase(source.getType())) {
            // Only a valid, unconditional one-column unique index proves keyset pagination is lossless.
            String sql = """
                select a.attname as name, t.typname as type, a.attnotnull and exists (
                    select 1 from pg_catalog.pg_index i where i.indrelid=c.oid and i.indisunique and i.indisvalid
                    and i.indpred is null and i.indnkeyatts=1 and i.indkey[0]=a.attnum
                ) as sortable
                from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                join pg_catalog.pg_attribute a on a.attrelid=c.oid join pg_catalog.pg_type t on t.oid=a.atttypid
                where n.nspname=? and c.relname=? and c.relkind in ('r','p','v','m','f') and a.attnum>0 and not a.attisdropped
                order by a.attnum
                """;
            @SuppressWarnings("unchecked")
            var rows = (List<Map<String,Object>>) queries.executeDataset(sql, source.getId(), List.of(schema, table), 2000).get("rows");
            columns = rows.stream().map(row -> new Field((String) row.get("name"), (String) row.get("type"), null, true,
                Boolean.TRUE.equals(row.get("sortable")))).toList();
        } else {
            var metadata = discovery.discover(source, new SchemaDiscoverRequest(schema, table, 500, 0, true, false, false, false, false));
            if (!"SUCCESS".equalsIgnoreCase(metadata.status())) throw conflict("无法读取成员表结构");
            var physical = metadata.tables().stream().filter(t -> schema.equals(t.schema()) && table.equals(t.name())).findFirst()
                .orElseThrow(() -> conflict("成员表不存在"));
            columns = physical.columns().stream().map(c -> new Field(c.name(), c.nativeType(), null, true,
                !c.nullable() && physical.primaryKeys().equals(List.of(c.name())))).toList();
        }
        if (columns.isEmpty()) throw conflict("成员表不存在或没有可对外字段");
        var strategies = masking.resolveContext(dataset, columns.stream().map(Field::name).toList()).columnStrategies();
        var keys = new HashMap<String, String>();
        String prefix = CatalogAssetKey.dataset(dataset) + "/column:";
        for (var c : columns) keys.put(c.name(), prefix + c.name().trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.:-]+", "_"));
        Map<String, String> classifications = new HashMap<>();
        for (var fact : levels.findBySubjectTypeAndSubjectKeyIn("COLUMN", keys.values())) {
            classifications.put(fact.getSubjectKey(), DataSecurityLevel.parse(fact.getEffectiveLevel()).code());
        }
        return columns.stream().map(c -> {
            boolean sortable = strategies.keySet().stream().noneMatch(c.name()::equalsIgnoreCase)
                && CURSOR_TYPES.contains(Objects.toString(c.type(), "").toLowerCase(Locale.ROOT));
            return new Field(c.name(), c.type(), classifications.get(keys.get(c.name())), sortable, sortable && c.automatic());
        }).toList();
    }

    // Values whose JDBC representation can round-trip through a JSON cursor.
    private static final Set<String> CURSOR_TYPES = Set.of("uuid", "int2", "int4", "int8", "smallint", "integer", "int", "bigint",
        "numeric", "decimal", "varchar", "nvarchar", "text", "bpchar", "char", "string", "date", "timestamp", "timestamptz");

    private void verifySortKey(CatalogDataset dataset, Field field) {
        if (field.automatic()) return;
        String column = sqlBuilder.quoteColumn(dataset, field.name());
        String from = sqlBuilder.quoteColumn(dataset, dataset.getHiveDatabase()) + "." +
            sqlBuilder.quoteColumn(dataset, Objects.toString(dataset.getHiveTable(), dataset.getName()));
        String sql = "select 1 from " + from + " group by " + column + " having " + column + " is null or count(*) > 1 limit 1";
        if (!((List<?>) queries.executeDataset(sql, dataset.getSourceId(), List.of(), 1).get("rows")).isEmpty())
            throw conflict("指定的翻页字段含空值或重复值：" + field.name());
    }

    private List<Plan> plan(CatalogDataProduct product, String dept) {
        List<Plan> result = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        var existing = apis.findByProductId(product.getId());
        for (var member : members.findByProductIdOrderBySortOrderAsc(product.getId())) {
            if ("GOV_INDICATOR".equals(member.getAssetType())) continue;
            String code = null;
            String memberName = null;
            try {
                var asset = assets.findVisibleAsset(member.getRefId(), dept).orElseThrow(() -> conflict("成员资产不存在或无权查看"));
                if (!member.getAssetType().equals(asset.assetType()) || !member.getAssetKey().equals(asset.assetKey()))
                    throw conflict("成员资产标识已变化，请重新选择成员");
                memberName = asset.displayName();
                var dataset = dataset(asset);
                if (memberName == null || memberName.isBlank()) memberName = dataset.getName();
                if (product.getCode() == null || product.getCode().isBlank()) throw conflict("请先填写产品编码再发布");
                var classification = levels.findBySubjectTypeAndSubjectKey("ASSET", CatalogAssetKey.dataset(dataset));
                if (classification.isEmpty() || !CatalogClassificationService.STATUS_PROPAGATED.equals(classification.orElseThrow().getPropagationStatus())) {
                    throw conflict("成员资产密级尚未生效，请在分级分类中核对后重试");
                }
                var api = existing.stream().filter(a -> member.getAssetType().equals(a.getMemberAssetType())
                    && member.getAssetKey().equals(a.getMemberAssetKey())).findFirst().orElseGet(SvcApi::new);
                code = member.getApiCode();
                if (code == null || code.isBlank()) {
                    String table = Objects.toString(dataset.getHiveTable(), dataset.getName()).trim().toLowerCase(Locale.ROOT)
                        .replaceFirst("^v_", "").replaceFirst("^svc_", "").replaceAll("[^a-z0-9_.-]+", "_").replaceFirst("^[^a-z0-9]+", "");
                    if (table.isEmpty()) throw conflict("请为成员指定接口编码");
                    code = api.getId() == null ? product.getCode() + "." + table : api.getCode();
                }
                if (api.getId() != null && !code.equals(api.getCode())) throw conflict("已生成的接口编码不能更改");
                if (!code.matches("[A-Za-z0-9][A-Za-z0-9_.-]{1,63}")) throw conflict("接口编码超长或含无效字符");
                if (!codes.add(code.toLowerCase(Locale.ROOT)) ||
                    (api.getId() == null && apis.findFirstByCodeIgnoreCase(code).isPresent())) throw conflict("接口编码重名");
                var available = fields(dataset);
                var selected = member.getSharedFields() == null ? null : new LinkedHashSet<>(Arrays.asList(member.getSharedFields()));
                var chosen = available.stream().filter(f -> selected == null || selected.contains(f.name())).toList();
                if (chosen.isEmpty()) throw conflict("没有可对外字段");
                if (selected != null && chosen.size() != selected.size()) throw conflict("选定字段已不存在");
                var ceiling = DataSecurityLevel.parse(product.getClassification());
                DataSecurityLevel floor = ceiling;
                for (Field field : chosen) {
                    var level = DataSecurityLevel.parse(field.classification());
                    if (level != null && ceiling != null && level.number() > ceiling.number()) throw conflict("字段超出产品密级：" + field.name());
                    if (level != null && (floor == null || level.number() > floor.number())) floor = level;
                }
                Field cursor = chosen.stream().filter(Field::sortable)
                    .filter(f -> member.getSortColumn() == null ? f.automatic() : f.name().equals(member.getSortColumn()))
                    .findFirst().orElseThrow(() -> conflict("请选入主键或指定非空、唯一且无需脱敏的翻页字段"));
                verifySortKey(dataset, cursor);
                String sort = cursor.name();
                var columns = chosen.stream().map(f -> new ApiFieldDto(f.name(), f.type(), false, null)).toList();
                var request = new ApiServiceUpsertRequest(code, api.getId() == null ? dataset.getName() : api.getName(), dataset.getId(), null, null,
                    floor == null ? null : floor.code(), null, null, null, null, columns, api.getTags(), api.getDescription());
                result.add(new Plan(member, api, request, new Check(member.getRefId(), memberName, code, null, chosen.stream().map(Field::name).toList(), sort)));
            } catch (ResponseStatusException ex) {
                if (ex.getStatusCode() != HttpStatus.NOT_FOUND && ex.getStatusCode() != HttpStatus.CONFLICT) throw ex;
                result.add(new Plan(member, null, null, new Check(member.getRefId(), memberName, code, ex.getReason(), List.of(), null)));
            }
        }
        return result;
    }

    public void publish(CatalogDataProduct product, String dept, SharingApproval.Action action) {
        var plans = plan(product, dept);
        if (plans.isEmpty()) throw conflict("至少需要一个成员资产才能发布");
        for (var item : plans) if (item.check.reason() != null) throw conflict(Objects.toString(item.check.memberName(), "成员资产") + "：" + item.check.reason());
        String actor = SecurityUtils.getCurrentUserLogin().orElseThrow();
        var obsolete = new HashSet<>(apis.findByProductId(product.getId()));
        plans.forEach(item -> obsolete.remove(item.api));
        var removed = obsolete.stream().filter(api -> "PUBLISHED".equals(api.getStatus())).map(SvcApi::getCode).sorted().toList();
        var change = new PublicationChange(plans.stream().map(Plan::check).toList(), removed, product.getClassification());
        approval.authorize(new SharingApproval.Request(action, product.getId(), actor, change),
            request -> audit.auditActionStrict("PRODUCT_SHARING_DECISION", AuditStage.SUCCESS, product.getId().toString(), request));
        for (var item : plans) {
            item.api.bindProduct(product.getId(), product.getCode(), item.member.getAssetType(), item.member.getAssetKey(), item.check.sortColumn());
            catalog.publishMember(item.api, item.request, actor);
            item.member.configureSharing(item.check.fields().toArray(String[]::new), item.check.sortColumn(), item.check.code());
        }
        disable(obsolete, actor);
    }

    public void offline(UUID productId) {
        disable(apis.findByProductId(productId), SecurityUtils.getCurrentUserLogin().orElseThrow());
    }

    private void disable(Collection<SvcApi> obsolete, String actor) {
        for (var api : obsolete) if ("PUBLISHED".equals(api.getStatus())) catalog.disable(api.getId(), actor);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
