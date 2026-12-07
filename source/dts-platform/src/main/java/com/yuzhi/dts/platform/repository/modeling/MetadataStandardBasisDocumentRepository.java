package com.yuzhi.dts.platform.repository.modeling;

import com.yuzhi.dts.platform.domain.modeling.MetadataStandardBasisDocument;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface MetadataStandardBasisDocumentRepository extends JpaRepository<MetadataStandardBasisDocument, UUID> {
    List<MetadataStandardBasisDocument> findByStandardTypeAndTargetStandardIdOrderByCreatedDateAsc(
        String standardType,
        UUID targetStandardId
    );

    List<MetadataStandardBasisDocument> findByStandardTypeAndTargetStandardIdInOrderByCreatedDateAsc(
        String standardType,
        Collection<UUID> targetStandardIds
    );

    List<MetadataStandardBasisDocument> findByStandardTypeAndTargetStandardKeyOrderByCreatedDateAsc(
        String standardType,
        String targetStandardKey
    );

    List<MetadataStandardBasisDocument> findByStandardTypeAndTargetStandardKeyInOrderByCreatedDateAsc(
        String standardType,
        Collection<String> targetStandardKeys
    );

    List<MetadataStandardBasisDocument> findByStandardTypeAndBasisAttachmentIdIn(
        String standardType,
        Collection<UUID> basisAttachmentIds
    );

    List<MetadataStandardBasisDocument> findByStandardTypeAndDocumentStandardId(String standardType, UUID documentStandardId);

    void deleteByStandardTypeAndTargetStandardId(String standardType, UUID targetStandardId);

    void deleteByStandardTypeAndTargetStandardKey(String standardType, String targetStandardKey);
}
