package com.examplatform.assessment.persistence;

import com.examplatform.assessment.domain.question.QuestionBank;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QuestionBankRepository extends JpaRepository<QuestionBank, UUID> {

    List<QuestionBank> findAllByOrderByNameAsc();
}
