package com.yuzhi.dts.platform.domain.catalog;

import com.yuzhi.dts.platform.domain.AbstractAuditingEntity;
import jakarta.persistence.*;
import java.io.Serializable;
import java.util.UUID;

/**
 * A data product (数据产品). Members live in {@code catalog_data_product_member}. The old prototype columns
 * {@code dataset_ids}, {@code indicator_codes}, {@code lifecycle_status}, {@code visibility} and {@code consumer_entry}
 * stay in the table for rollback but are no longer read or written (Sprint110 F7).
 */
@Entity
@Table(name = "catalog_data_product")
public class CatalogDataProduct extends AbstractAuditingEntity<UUID> implements Serializable {

	public static final String STATUS_DRAFT = "DRAFT";
	public static final String STATUS_PUBLISHED = "PUBLISHED";
	public static final String STATUS_OFFLINE = "OFFLINE";

	@Id
	@GeneratedValue
	@Column(name = "id", columnDefinition = "uuid")
	private UUID id;

	@Column(name = "name", length = 128, nullable = false)
	private String name;

	@Column(name = "code", length = 64, unique = true)
	private String code;

	@Column(name = "owner_dept", length = 64)
	private String ownerDept;

	@Column(name = "description", length = 2048)
	private String description;

	@Column(name = "classification", length = 32)
	private String classification;

	@Column(name = "freshness_sla", length = 64)
	private String freshnessSla;

	@Column(name = "status", length = 32)
	private String status = STATUS_DRAFT;

	@Override
	public UUID getId() { return id; }
	public void setId(UUID id) { this.id = id; }
	public String getName() { return name; }
	public void setName(String name) { this.name = name; }
	public String getCode() { return code; }
	public void setCode(String code) { this.code = code; }
	public String getOwnerDept() { return ownerDept; }
	public void setOwnerDept(String ownerDept) { this.ownerDept = ownerDept; }
	public String getDescription() { return description; }
	public void setDescription(String description) { this.description = description; }
	public String getClassification() { return classification; }
	public void setClassification(String classification) { this.classification = classification; }
	public String getFreshnessSla() { return freshnessSla; }
	public void setFreshnessSla(String freshnessSla) { this.freshnessSla = freshnessSla; }
	public String getStatus() { return status; }
	public void setStatus(String status) { this.status = status; }
}
