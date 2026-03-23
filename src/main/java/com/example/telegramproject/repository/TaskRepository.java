package com.example.telegramproject.repository;

import com.example.telegramproject.entity.Task;
import com.example.telegramproject.entity.TaskPriority;
import com.example.telegramproject.entity.TaskStatus;
import com.example.telegramproject.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface TaskRepository extends JpaRepository<Task, Long> {
    List<Task> findByUser(User user);
    List<Task> findByUserAndStatus(User user, TaskStatus status);

    List<Task> findByUserAndDueDateBeforeAndStatusNot(User user, LocalDateTime date, TaskStatus status);

    List<Task> findByUserAndDueDateBetweenAndStatusNot(User user, LocalDateTime start, LocalDateTime end, TaskStatus status);

    List<Task> findByUserAndTitleContainingIgnoreCaseAndStatusNot(User user, String title, TaskStatus status);

    List<Task> findByUserAndTags_NameAndStatusNot(User user, String tagName, TaskStatus status);

    @Query("SELECT COUNT(t) FROM Task t WHERE t.user = :user AND t.status = 'COMPLETED' AND t.updatedAt >= :start AND t.updatedAt <= :end")
    long countCompletedTasksInPeriod(@Param("user") User user, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT COUNT(t) FROM Task t WHERE t.user = :user AND t.status = 'COMPLETED'")
    long countAllCompletedTasks(@Param("user") User user);

    @Query("SELECT COUNT(t) FROM Task t WHERE t.user = :user")
    long countAllTasks(@Param("user") User user);

    @Query("SELECT t FROM Task t WHERE t.reminderDate IS NOT NULL AND t.reminderDate <= :now AND t.status != 'COMPLETED'")
    List<Task> findTasksToRemind(@Param("now") LocalDateTime now);
    
    List<Task> findByUserAndPriorityAndStatusNot(User user, TaskPriority priority, TaskStatus status);
}
