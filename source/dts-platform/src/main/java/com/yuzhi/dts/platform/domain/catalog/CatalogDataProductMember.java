package com.yuzhi.dts.platform.domain.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * One member of a data product: a catalog asset or a core indicator. The member is anchored by the shared asset
 * identity (asset type + asset key, domain rule A3); {@code refId} is the catalog asset id or indicator definition id
 * used to show its current name and open it.
 */
@Entity
@Table(name = "catalog_data_product_member")
public class CatalogDataProductMember {

    @Id
    @Column(name = "id", columnDefinition = "uuid")
    private UUID id;

    @Column(name = "product_id", columnDefinition = "uuid", nullable = false)
    private UUID productId;

    @Column(name = "asset_type", length = 64, nullable = false)
    private String assetType;

    @Column(name = "asset_key", length = 512, nullable = false)
    private String assetKey;

    @Column(name = "ref_id", columnDefinition = "uuid", nullable = false)
    private UUID refId;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    protected CatalogDataProductMember() {}

    public CatalogDataProductMember(UUID productId, String assetType, String assetKey, UUID refId, int sortOrder) {
        this.id = UUID.randomUUID();
        this.productId = productId;
        this.assetType = assetType;
        this.assetKey = assetKey;
        this.refId = refId;
        this.sortOrder = sortOrder;
    }

    public UUID getId() {
        return id;
    }

    public UUID getProductId() {
        return productId;
    }

    public String getAssetType() {
        return assetType;
    }

    public String getAssetKey() {
        return assetKey;
    }

    public UUID getRefId() {
        return refId;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    @Column(name = "shared_fields", columnDefinition = "text[]")
    private String[] sharedFields;
    @Column(name = "sort_column")
    private String sortColumn;

    @Column(name = "api_code")
    private String apiCode;

    public String getApiCode() { return apiCode; }
    public String[] getSharedFields() { return sharedFields; }
    public String getSortColumn() { return sortColumn; }
    public void configureSharing(String[] fields, String sortColumn, String apiCode) {
        this.apiCode = apiCode;
        this.sharedFields = fields;
        this.sortColumn = sortColumn;
    }

}
