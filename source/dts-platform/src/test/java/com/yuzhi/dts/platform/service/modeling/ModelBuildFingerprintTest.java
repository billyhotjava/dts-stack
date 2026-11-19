package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldRole;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Grain;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationPolicy;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.LoadStrategy;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.StandardBinding;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelBuildFingerprintTest {

    private static final UUID PLAN_ID = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID DOMAIN_ID = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private static final UUID MODEL_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    private final ModelSpecSnapshotCodec codec = new ModelSpecSnapshotCodec(new ObjectMapper().findAndRegisterModules());

    @Test
    void descriptionDisplayNameAndStandardBindingsDoNotChangeBuildFingerprint() {
        ModelSpecView r1 = view(
            "订单主表",
            "初始表说明",
            new ImplementationPolicy("ods_orders", LoadStrategy.FULL, 90, List.of("dt")),
            List.of(
                new ModelField("order_id", "订单号", "bigint", false, null, FieldRole.KEY, "INTERNAL", null, false, null),
                new ModelField("amount", "金额", "numeric(18,2)", true, null, FieldRole.MEASURE, "INTERNAL", null, false, null)
            ),
            List.of()
        );
        ModelSpecView r2 = view(
            "订单主表（已补充口径）",
            "更新后的业务说明，仅修订注释",
            new ImplementationPolicy("ods_orders", LoadStrategy.FULL, 90, List.of("dt")),
            List.of(
                new ModelField("order_id", "订单主键编号", "bigint", false, null, FieldRole.KEY, "CONFIDENTIAL", null, false, null),
                new ModelField("amount", "含税总金额", "numeric(18,2)", true, null, FieldRole.MEASURE, "CONFIDENTIAL", null, false, null)
            ),
            List.of(new StandardBinding("order_id", UUID.randomUUID(), 1, null, null, null, null, "CONFIDENTIAL"))
        );

        String fp1 = ModelBuildFingerprint.fromView(r1);
        String fp2 = ModelBuildFingerprint.fromView(r2);

        assertThat(fp1).matches("[0-9a-f]{64}");
        assertThat(fp2).isEqualTo(fp1);
        assertThat(ModelBuildFingerprint.fromSnapshotJson(codec.write(r1))).isEqualTo(fp1);
        assertThat(ModelBuildFingerprint.fromSnapshotJson(codec.write(r2))).isEqualTo(fp2);
    }

    @Test
    void columnTypeNullabilityAdditionRemovalOrPhysicalNameChangesBuildFingerprint() {
        ModelSpecView base = view(
            "ods_orders",
            "base",
            new ImplementationPolicy("ods_orders", LoadStrategy.FULL, null, List.of()),
            List.of(
                new ModelField("order_id", "订单号", "bigint", false, null, FieldRole.KEY, null, null, false, null),
                new ModelField("amount", "金额", "numeric(18,2)", true, null, FieldRole.MEASURE, null, null, false, null)
            ),
            List.of()
        );
        ModelSpecView addedColumn = view(
            "ods_orders",
            "base",
            new ImplementationPolicy("ods_orders", LoadStrategy.FULL, null, List.of()),
            List.of(
                new ModelField("order_id", "订单号", "bigint", false, null, FieldRole.KEY, null, null, false, null),
                new ModelField("amount", "金额", "numeric(18,2)", true, null, FieldRole.MEASURE, null, null, false, null),
                new ModelField("currency", "币种", "varchar(16)", true, null, FieldRole.ATTRIBUTE, null, null, false, null)
            ),
            List.of()
        );
        ModelSpecView changedNullability = view(
            "ods_orders",
            "base",
            new ImplementationPolicy("ods_orders", LoadStrategy.FULL, null, List.of()),
            List.of(
                new ModelField("order_id", "订单号", "bigint", false, null, FieldRole.KEY, null, null, false, null),
                new ModelField("amount", "金额", "numeric(18,2)", false, null, FieldRole.MEASURE, null, null, false, null)
            ),
            List.of()
        );
        ModelSpecView changedPhysicalTable = view(
            "ods_orders",
            "base",
            new ImplementationPolicy("ods_orders_v2", LoadStrategy.FULL, null, List.of()),
            List.of(
                new ModelField("order_id", "订单号", "bigint", false, null, FieldRole.KEY, null, null, false, null),
                new ModelField("amount", "金额", "numeric(18,2)", true, null, FieldRole.MEASURE, null, null, false, null)
            ),
            List.of()
        );

        String baseFp = ModelBuildFingerprint.fromView(base);
        assertThat(ModelBuildFingerprint.fromView(addedColumn)).isNotEqualTo(baseFp);
        assertThat(ModelBuildFingerprint.fromView(changedNullability)).isNotEqualTo(baseFp);
        assertThat(ModelBuildFingerprint.fromView(changedPhysicalTable)).isNotEqualTo(baseFp);
    }

    private ModelSpecView view(
        String name,
        String description,
        ImplementationPolicy policy,
        List<ModelField> fields,
        List<StandardBinding> standardBindings
    ) {
        CreateModelSpecCommand command = new CreateModelSpecCommand(
            PLAN_ID,
            DOMAIN_ID,
            ModelType.SOURCE,
            Layer.ODS,
            name,
            description,
            ImplementationMode.DESIGNER_GENERATED,
            "table",
            null,
            null,
            new Grain("one row per order", List.of("order_id")),
            null,
            null,
            fields,
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            standardBindings,
            null,
            null,
            null,
            "idempotency-key",
            null,
            null,
            policy,
            null
        );
        return codec.toCreatedView(MODEL_ID, command, NOW);
    }
}
