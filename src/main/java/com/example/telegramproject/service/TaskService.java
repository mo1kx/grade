package com.example.telegramproject.service;

import com.example.telegramproject.entity.*;
import com.example.telegramproject.repository.TagRepository;
import com.example.telegramproject.repository.TaskRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class TaskService {
    private final TaskRepository taskRepository;
    private final TagRepository tagRepository;

    @Transactional
    public Task createTask(Task task) {
        processTags(task);
        return taskRepository.save(task);
    }

    @Transactional
    public Task updateTask(Long taskId, Task updatedTask) {
        Optional<Task> existingTaskOpt = taskRepository.findById(taskId);
        if (existingTaskOpt.isEmpty()) {
            throw new IllegalArgumentException("Задача с ID " + taskId + " не найдена");
        }
        
        Task existingTask = existingTaskOpt.get();
        
        // Обновляем поля
        if (updatedTask.getTitle() != null) {
            existingTask.setTitle(updatedTask.getTitle());
        }
        if (updatedTask.getDescription() != null) {
            existingTask.setDescription(updatedTask.getDescription());
        }
        if (updatedTask.getPriority() != null) {
            existingTask.setPriority(updatedTask.getPriority());
        }
        if (updatedTask.getCategory() != null) {
            existingTask.setCategory(updatedTask.getCategory());
        }
        if (updatedTask.getDueDate() != null) {
            existingTask.setDueDate(updatedTask.getDueDate());
        }
        if (updatedTask.getReminderDate() != null) {
            existingTask.setReminderDate(updatedTask.getReminderDate());
        }
        if (updatedTask.getRecurrenceType() != null) {
            existingTask.setRecurrenceType(updatedTask.getRecurrenceType());
        }
        
        // Обрабатываем теги заново
        processTags(existingTask);
        
        return taskRepository.save(existingTask);
    }

    private void processTags(Task task) {
        Set<Tag> tags = new HashSet<>();
        extractTags(task.getTitle(), tags);
        extractTags(task.getDescription(), tags);
        task.setTags(tags);
    }

    private void extractTags(String text, Set<Tag> tags) {
        if (text == null) return;
        Pattern pattern = Pattern.compile("#(\\w+)");
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String tagName = matcher.group(1).toLowerCase();
            Tag tag = tagRepository.findByName(tagName)
                    .orElseGet(() -> tagRepository.save(new Tag(null, tagName)));
            tags.add(tag);
        }
    }

    public List<Task> searchTasks(User user, String query) {
        if (query.startsWith("#")) {
            String tagName = query.substring(1).toLowerCase();
            return taskRepository.findByUserAndTags_NameAndStatusNot(user, tagName, TaskStatus.COMPLETED);
        }
        
        // Поиск по дате (форматы: "2024-01-15", "2024-01-15 10:30", "сегодня", "завтра")
        if (isDateQuery(query)) {
            return searchTasksByDate(user, query);
        }
        
        return taskRepository.findByUserAndTitleContainingIgnoreCaseAndStatusNot(user, query, TaskStatus.COMPLETED);
    }
    
    private boolean isDateQuery(String query) {
        String lowerQuery = query.toLowerCase().trim();
        return lowerQuery.equals("сегодня") || 
               lowerQuery.equals("завтра") ||
               query.matches("\\d{4}-\\d{2}-\\d{2}") ||
               query.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}");
    }
    
    private List<Task> searchTasksByDate(User user, String query) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime startDate;
        LocalDateTime endDate;
        
        String lowerQuery = query.toLowerCase().trim();
        
        if (lowerQuery.equals("сегодня")) {
            startDate = now.withHour(0).withMinute(0).withSecond(0);
            endDate = now.withHour(23).withMinute(59).withSecond(59);
        } else if (lowerQuery.equals("завтра")) {
            startDate = now.plusDays(1).withHour(0).withMinute(0).withSecond(0);
            endDate = now.plusDays(1).withHour(23).withMinute(59).withSecond(59);
        } else if (query.matches("\\d{4}-\\d{2}-\\d{2}")) {
            // Формат: ГГГГ-ММ-ДД
            startDate = LocalDateTime.parse(query + "T00:00:00");
            endDate = LocalDateTime.parse(query + "T23:59:59");
        } else if (query.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")) {
            // Формат: ГГГГ-ММ-ДД ЧЧ:ММ
            String isoDate = query.replace(" ", "T") + ":00";
            startDate = LocalDateTime.parse(isoDate);
            endDate = startDate.plusHours(1); // Ищем в пределах часа
        } else {
            return List.of();
        }
        
        return taskRepository.findByUserAndDueDateBetweenAndStatusNot(user, startDate, endDate, TaskStatus.COMPLETED);
    }

    @Transactional
    public void completeTask(Long taskId) {
        taskRepository.findById(taskId).ifPresent(task -> {
            if (task.getRecurrenceType() != null && task.getRecurrenceType() != RecurrenceType.NONE) {
                // Если задача повторяющаяся, переносим дату
                LocalDateTime nextDueDate = calculateNextDueDate(task.getDueDate(), task.getRecurrenceType());
                task.setDueDate(nextDueDate);
                
                // Переносим и напоминание, если оно было
                if (task.getReminderDate() != null) {
                    task.setReminderDate(calculateNextDueDate(task.getReminderDate(), task.getRecurrenceType()));
                }
                
                taskRepository.save(task);
            } else {
                task.setStatus(TaskStatus.COMPLETED);
                taskRepository.save(task);
            }
        });
    }

    private LocalDateTime calculateNextDueDate(LocalDateTime current, RecurrenceType type) {
        if (current == null) return null;
        return switch (type) {
            case DAILY -> current.plusDays(1);
            case WEEKLY -> current.plusWeeks(1);
            case MONTHLY -> current.plusMonths(1);
            case WEEKDAYS -> {
                LocalDateTime next = current.plusDays(1);
                while (next.getDayOfWeek().getValue() > 5) { // 6 = Saturday, 7 = Sunday
                    next = next.plusDays(1);
                }
                yield next;
            }
            default -> current;
        };
    }

    public List<Task> getActiveTasks(User user) {
        return taskRepository.findByUserAndStatus(user, TaskStatus.PENDING);
    }

    public Optional<Task> getTaskById(Long taskId) {
        return taskRepository.findById(taskId);
    }

    public void deleteTask(Long taskId) {
        taskRepository.deleteById(taskId);
    }

    public List<Task> getTasksByFilter(User user, String filter) {
        LocalDateTime now = LocalDateTime.now();
        return switch (filter) {
            case "TODAY" -> getTasksDueToday(user);
            case "WEEK" -> taskRepository.findByUserAndDueDateBetweenAndStatusNot(
                    user, now, now.plusWeeks(1), TaskStatus.COMPLETED);
            case "OVERDUE" -> taskRepository.findByUserAndDueDateBeforeAndStatusNot(
                    user, now, TaskStatus.COMPLETED);
            case "PRIORITY_HIGH" -> taskRepository.findByUserAndPriorityAndStatusNot(
                    user, TaskPriority.HIGH, TaskStatus.COMPLETED);
            case "PRIORITY_MEDIUM" -> taskRepository.findByUserAndPriorityAndStatusNot(
                    user, TaskPriority.MEDIUM, TaskStatus.COMPLETED);
            case "PRIORITY_LOW" -> taskRepository.findByUserAndPriorityAndStatusNot(
                    user, TaskPriority.LOW, TaskStatus.COMPLETED);
            default -> getActiveTasks(user);
        };
    }

    public List<Task> getTasksDueToday(User user) {
        LocalDateTime now = LocalDateTime.now();
        return taskRepository.findByUserAndDueDateBetweenAndStatusNot(
                user, 
                now.withHour(0).withMinute(0).withSecond(0), 
                now.withHour(23).withMinute(59).withSecond(59), 
                TaskStatus.COMPLETED);
    }
}
