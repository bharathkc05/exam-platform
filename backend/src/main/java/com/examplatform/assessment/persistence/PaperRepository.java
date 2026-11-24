package com.examplatform.assessment.persistence;

import com.examplatform.assessment.domain.paper.ExamPaper;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaperRepository extends JpaRepository<ExamPaper, UUID> {

    List<ExamPaper> findAllByOwnerIdOrderByCreatedAtDesc(UUID ownerId);
}
