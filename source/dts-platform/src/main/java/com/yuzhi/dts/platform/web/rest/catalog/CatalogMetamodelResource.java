package com.yuzhi.dts.platform.web.rest.catalog;

import static com.yuzhi.dts.platform.web.rest.catalog.CatalogResourceHelper.CATALOG_MAINTAINER_EXPRESSION;

import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelAttribute;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelRelation;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetamodelType;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogMetamodelService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog")
@PreAuthorize("isAuthenticated()")
public class CatalogMetamodelResource {

    private final CatalogMetamodelService metamodelService;

    public CatalogMetamodelResource(CatalogMetamodelService metamodelService) {
        this.metamodelService = metamodelService;
    }

    // -------------------------------------------------------------------------
    // Metamodel Types
    // -------------------------------------------------------------------------

    @GetMapping("/metamodel/types")
    public ApiResponse<List<CatalogMetamodelType>> listTypes(
        @RequestParam(required = false) String category,
        @RequestParam(required = false) Boolean enabledOnly
    ) {
        return ApiResponses.ok(metamodelService.listTypes(category, enabledOnly));
    }

    @GetMapping("/metamodel/types/{id}")
    public ApiResponse<CatalogMetamodelType> getType(@PathVariable UUID id) {
        return ApiResponses.ok(metamodelService.getType(id));
    }

    @PostMapping("/metamodel/types")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelType> createType(@RequestBody CatalogMetamodelService.TypeRequest body) {
        return ApiResponses.ok(metamodelService.createType(body, currentUser()));
    }

    @PutMapping("/metamodel/types/{id}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelType> updateType(
        @PathVariable UUID id,
        @RequestBody CatalogMetamodelService.TypeRequest body
    ) {
        return ApiResponses.ok(metamodelService.updateType(id, body, currentUser()));
    }

    @DeleteMapping("/metamodel/types/{id}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Boolean> deleteType(@PathVariable UUID id) {
        metamodelService.deleteType(id, currentUser());
        return ApiResponses.ok(Boolean.TRUE);
    }

    // -------------------------------------------------------------------------
    // Metamodel Attributes
    // -------------------------------------------------------------------------

    @GetMapping("/metamodel/attributes")
    public ApiResponse<List<CatalogMetamodelAttribute>> listAttributes(
        @RequestParam(required = false) String typeCode,
        @RequestParam(required = false) Boolean enabledOnly
    ) {
        return ApiResponses.ok(metamodelService.listAttributes(typeCode, enabledOnly));
    }

    @PostMapping("/metamodel/attributes")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelAttribute> createAttribute(@RequestBody CatalogMetamodelService.AttributeRequest body) {
        return ApiResponses.ok(metamodelService.createAttribute(body, currentUser()));
    }

    @PutMapping("/metamodel/attributes/{id}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelAttribute> updateAttribute(
        @PathVariable UUID id,
        @RequestBody CatalogMetamodelService.AttributeRequest body
    ) {
        return ApiResponses.ok(metamodelService.updateAttribute(id, body, currentUser()));
    }

    @DeleteMapping("/metamodel/attributes/{id}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Boolean> deleteAttribute(@PathVariable UUID id) {
        metamodelService.deleteAttribute(id, currentUser());
        return ApiResponses.ok(Boolean.TRUE);
    }

    // -------------------------------------------------------------------------
    // Metamodel Relations
    // -------------------------------------------------------------------------

    @GetMapping("/metamodel/relations")
    public ApiResponse<List<CatalogMetamodelRelation>> listRelations(
        @RequestParam(required = false) String typeCode,
        @RequestParam(required = false) Boolean enabledOnly
    ) {
        return ApiResponses.ok(metamodelService.listRelations(typeCode, enabledOnly));
    }

    @PostMapping("/metamodel/relations")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelRelation> createRelation(@RequestBody CatalogMetamodelService.RelationRequest body) {
        return ApiResponses.ok(metamodelService.createRelation(body, currentUser()));
    }

    @PutMapping("/metamodel/relations/{id}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelRelation> updateRelation(
        @PathVariable UUID id,
        @RequestBody CatalogMetamodelService.RelationRequest body
    ) {
        return ApiResponses.ok(metamodelService.updateRelation(id, body, currentUser()));
    }

    @DeleteMapping("/metamodel/relations/{id}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Boolean> deleteRelation(@PathVariable UUID id) {
        metamodelService.deleteRelation(id, currentUser());
        return ApiResponses.ok(Boolean.TRUE);
    }

    // -------------------------------------------------------------------------
    // Asset Custom Attributes & Relations
    // -------------------------------------------------------------------------

    @GetMapping("/assets-v2/{assetId}/custom-attributes")
    public ApiResponse<CatalogMetamodelService.AssetCustomAttributesView> getAssetCustomAttributes(
        @PathVariable UUID assetId,
        @RequestParam(required = false) String typeCode,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(metamodelService.getAssetCustomAttributes(assetId, typeCode, activeDept));
    }

    @PutMapping("/assets-v2/{assetId}/custom-attributes")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelService.AssetCustomAttributesView> saveAssetCustomAttributes(
        @PathVariable UUID assetId,
        @RequestBody CatalogMetamodelService.AssetCustomAttributesRequest body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        String typeCode = body != null ? body.typeCode() : null;
        Map<String, Object> values = body != null ? body.values() : Map.of();
        return ApiResponses.ok(metamodelService.saveAssetCustomAttributes(assetId, typeCode, values, currentUser(), activeDept));
    }

    @GetMapping("/assets-v2/{assetId}/custom-relations")
    public ApiResponse<List<CatalogMetamodelService.CustomRelationView>> listAssetCustomRelations(
        @PathVariable UUID assetId,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(metamodelService.listCustomRelationsForAsset(assetId, activeDept));
    }

    @GetMapping("/assets-v2/{assetId}/custom-relations/impact")
    public ApiResponse<CatalogMetamodelService.ImpactGraphResult> getAssetCustomRelationImpact(
        @PathVariable UUID assetId,
        @RequestParam(defaultValue = "3") int depth,
        @RequestParam(defaultValue = "BOTH") String direction,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(metamodelService.findImpactNeighbors(assetId, depth, direction, activeDept));
    }

    @PostMapping("/assets-v2/{assetId}/custom-relations")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogMetamodelService.CustomRelationView> createAssetCustomRelation(
        @PathVariable UUID assetId,
        @RequestBody CatalogMetamodelService.RelationInstanceRequest body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        return ApiResponses.ok(metamodelService.createCustomRelationInstance(assetId, body, currentUser(), activeDept));
    }

    @DeleteMapping("/assets-v2/{assetId}/custom-relations/{instanceId}")
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Boolean> deleteAssetCustomRelation(
        @PathVariable UUID assetId,
        @PathVariable UUID instanceId,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        metamodelService.deleteCustomRelationInstance(assetId, instanceId, currentUser(), activeDept);
        return ApiResponses.ok(Boolean.TRUE);
    }

    private String currentUser() {
        return SecurityUtils.getCurrentUserLogin().orElse("system");
    }
}
