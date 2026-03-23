package com.example.telegramproject.bot;

import com.example.telegramproject.config.BotConfig;
import com.example.telegramproject.entity.*;
import com.example.telegramproject.service.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
public class TaskManagerBot extends TelegramLongPollingBot {

    private final BotConfig botConfig;
    private final UserService userService;
    private final TaskService taskService;
    private final UserDialogService dialogService;
    private final CategoryService categoryService;
    private final StatisticsService statisticsService;

    public TaskManagerBot(BotConfig botConfig, UserService userService, TaskService taskService, 
                          UserDialogService dialogService, CategoryService categoryService,
                          StatisticsService statisticsService) {
        super(botConfig.getToken());
        log.info("Initializing TaskManagerBot with name: {} and token: {}...", 
                botConfig.getName(), 
                botConfig.getToken().substring(0, 5) + "...");
        this.botConfig = botConfig;
        this.userService = userService;
        this.taskService = taskService;
        this.dialogService = dialogService;
        this.categoryService = categoryService;
        this.statisticsService = statisticsService;
    }

    @Override
    public String getBotUsername() {
        return botConfig.getName();
    }

    @Override
    public void onUpdateReceived(Update update) {
        log.info("!!! RECEIVED UPDATE FROM TELEGRAM !!!");
        log.info("Update details: {}", update);
        try {
            if (update.hasMessage() && update.getMessage().hasText()) {
                handleTextMessage(update);
            } else if (update.hasCallbackQuery()) {
                handleCallbackQuery(update);
            }
        } catch (Exception e) {
            log.error("Error processing update", e);
        }
    }

    private void handleTextMessage(Update update) {
        String text = update.getMessage().getText();
        long chatId = update.getMessage().getChatId();
        long userId = update.getMessage().getFrom().getId();

        // Регистрируем пользователя, если его нет
        userService.registerUser(userId, update.getMessage().getFrom().getFirstName(), 
                                update.getMessage().getFrom().getUserName());

        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        DialogState state = dialogOpt.map(UserDialog::getState).orElse(DialogState.NONE);

        // Поддержка алиасов команды создания задачи без слеша и с пробелом
        String normalizedText = text.trim().toLowerCase();
        if (normalizedText.equals("new task") || normalizedText.equals("/new task") ||
                normalizedText.equals("новая задача") || normalizedText.equals("/новая задача")) {
            startNewTaskDialog(chatId, userId);
            return;
        }

        if (text.startsWith("/")) {
            handleCommand(chatId, userId, text);
            return;
        }

        switch (state) {
            case WAITING_FOR_TASK_TITLE -> processTaskTitle(chatId, userId, text);
            case WAITING_FOR_TASK_DESCRIPTION -> processTaskDescription(chatId, userId, text);
            case WAITING_FOR_TASK_PRIORITY -> processPrioritySelection(chatId, userId, text);
            case WAITING_FOR_TASK_CATEGORY -> processCategorySelection(chatId, userId, text);
            case WAITING_FOR_TASK_DUE_DATE -> processTaskDueDate(chatId, userId, text);
            // Состояния для редактирования
            case WAITING_FOR_EDIT_TASK_TITLE -> processEditTaskTitle(chatId, userId, text);
            case WAITING_FOR_EDIT_TASK_DESCRIPTION -> processEditTaskDescription(chatId, userId, text);
            case WAITING_FOR_EDIT_TASK_DUE_DATE -> processEditTaskDueDate(chatId, userId, text);
            default -> sendMessage(chatId, "Используйте команды для управления ботом. Наберите /help для справки.");
        }
    }

    private void handleCommand(long chatId, long userId, String command) {
        // Сбрасываем текущий диалог при любой команде (кроме тех, что внутри диалога, если такие будут)
        if (!command.equals("/skip")) {
            dialogService.resetDialog(userId);
        }

        if (command.startsWith("/search")) {
            String[] parts = command.split(" ", 2);
            if (parts.length < 2 || parts[1].trim().isEmpty()) {
                sendMessage(chatId, "🔍 *Использование команды /search:*\n\n" +
                        "• По тексту: `/search купить молоко`\n" +
                        "• По тегу: `/search #работа`\n" +
                        "• По дате: `/search сегодня` или `/search 2024-01-15`\n\n" +
                        "Примеры:\n" +
                        "`/search купить`\n" +
                        "`/search #срочно`\n" +
                        "`/search завтра`\n" +
                        "`/search 2024-12-25`");
            } else {
                processSearch(chatId, userId, parts[1].trim());
            }
            return;
        }

        switch (command) {
            case "/start" -> sendWelcomeMessage(chatId, userId);
            case "/newtask" -> startNewTaskDialog(chatId, userId);
            case "/tasks" -> showTaskList(chatId, userId);
            case "/edit" -> startEditTaskDialog(chatId, userId);
            case "/stats" -> showStatistics(chatId, userId);
            case "/notifications" -> showNotificationsSettings(chatId, userId);
            case "/cancel" -> sendMessage(chatId, "Действие отменено.");
            case "/help" -> sendHelpMessage(chatId);
            default -> sendMessage(chatId, "Неизвестная команда. Введите /help для списка команд.");
        }
    }

    private void processSearch(long chatId, long userId, String query) {
        User user = userService.findById(userId).get();
        List<Task> tasks = taskService.searchTasks(user, query);

        if (tasks.isEmpty()) {
            String searchType = "";
            if (query.startsWith("#")) {
                searchType = "по тегу";
            } else if (query.toLowerCase().equals("сегодня") || query.toLowerCase().equals("завтра") || 
                       query.matches("\\d{4}-\\d{2}-\\d{2}")) {
                searchType = "по дате";
            } else {
                searchType = "по тексту";
            }
            sendMessage(chatId, String.format("По запросу \"%s\" (%s) ничего не найдено.\n\n" +
                    "💡 *Подсказка:* Вы можете искать:\n" +
                    "• По тексту: `/search купить молоко`\n" +
                    "• По тегу: `/search #работа`\n" +
                    "• По дате: `/search сегодня` или `/search 2024-01-15`", 
                    escapeMarkdown(query), searchType));
            return;
        }

        String searchType = "";
        if (query.startsWith("#")) {
            searchType = "по тегу";
        } else if (query.toLowerCase().equals("сегодня") || query.toLowerCase().equals("завтра") || 
                   query.matches("\\d{4}-\\d{2}-\\d{2}")) {
            searchType = "по дате";
        } else {
            searchType = "по тексту";
        }

        StringBuilder sb = new StringBuilder(String.format("🔍 *Результаты поиска %s \"%s\":*\n\n", 
                searchType, escapeMarkdown(query)));
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        for (Task task : tasks) {
            sb.append(String.format("*%s*\n", escapeMarkdown(task.getTitle())));
            if (task.getDescription() != null) sb.append(escapeMarkdown(task.getDescription())).append("\n");
            sb.append(String.format("Приоритет: %s | Категория: %s\n", 
                task.getPriority().getDisplayName(), 
                task.getCategory() != null ? escapeMarkdown(task.getCategory().getName()) : "Нет"));
            if (task.getDueDate() != null) sb.append("Срок: ").append(task.getDueDate().toString().replace("T", " ")).append("\n");
            sb.append("----------------------------\n");

            rows.add(List.of(
                createBtn("✅", "DONE_" + task.getId()),
                createBtn("✏️", "EDIT_" + task.getId()),
                createBtn("❌", "DELETE_" + task.getId())
            ));
        }

        markup.setKeyboard(rows);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText(sb.toString());
        message.setParseMode("Markdown");
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing search results", e);
            sendMessage(chatId, "Ошибка при выполнении поиска. Убедитесь, что текст не содержит спецсимволов.");
        }
    }

    private void showTaskList(long chatId, long userId) {
        showTaskList(chatId, userId, "ALL");
    }

    private void showTaskList(long chatId, long userId, String filter) {
        User user = userService.findById(userId).get();
        List<Task> tasks = taskService.getTasksByFilter(user, filter);

        String title = switch (filter) {
            case "TODAY" -> "📅 *Задачи на сегодня:*";
            case "WEEK" -> "🗓️ *Задачи на неделю:*";
            case "OVERDUE" -> "⚠️ *Просроченные задачи:*";
            case "PRIORITY_HIGH" -> "🔴 *Задачи с высоким приоритетом:*";
            case "PRIORITY_MEDIUM" -> "🟡 *Задачи со средним приоритетом:*";
            case "PRIORITY_LOW" -> "🟢 *Задачи с низким приоритетом:*";
            default -> "📋 *Все активные задачи:*";
        };

        if (tasks.isEmpty()) {
            sendMessage(chatId, title + "\n\nЗадач не найдено.");
            showFilterButtons(chatId);
            return;
        }

        StringBuilder sb = new StringBuilder(title).append("\n\n");
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        // Кнопки фильтров в начале
        rows.add(List.of(
            createBtn("Все", "FILTER_ALL"),
            createBtn("Сегодня", "FILTER_TODAY"),
            createBtn("Неделя", "FILTER_WEEK"),
            createBtn("⚠️", "FILTER_OVERDUE")
        ));
        rows.add(List.of(
            createBtn("🔴 Высокий", "FILTER_PRIORITY_HIGH"),
            createBtn("🟡 Средний", "FILTER_PRIORITY_MEDIUM"),
            createBtn("🟢 Низкий", "FILTER_PRIORITY_LOW")
        ));

        for (Task task : tasks) {
            sb.append(String.format("*%s*\n", escapeMarkdown(task.getTitle())));
            if (task.getDescription() != null) sb.append(escapeMarkdown(task.getDescription())).append("\n");
            sb.append(String.format("Приоритет: %s | Категория: %s\n", 
                task.getPriority().getDisplayName(), 
                task.getCategory() != null ? escapeMarkdown(task.getCategory().getName()) : "Нет"));
            if (task.getDueDate() != null) sb.append("Срок: ").append(task.getDueDate().toString().replace("T", " ")).append("\n");
            if (task.getRecurrenceType() != null && task.getRecurrenceType() != RecurrenceType.NONE) {
                sb.append("♻️ Повтор: ").append(task.getRecurrenceType().name()).append("\n");
            }
            sb.append("----------------------------\n");

            rows.add(List.of(
                createBtn("✅", "DONE_" + task.getId()),
                createBtn("✏️", "EDIT_" + task.getId()),
                createBtn("❌", "DELETE_" + task.getId())
            ));
        }

        markup.setKeyboard(rows);
        
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText(sb.toString());
        message.setParseMode("Markdown");
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing task list", e);
            sendMessage(chatId, "Ошибка при выводе списка задач.");
        }
    }

    private void showFilterButtons(long chatId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Выберите фильтр:");
        
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(
            createBtn("Все", "FILTER_ALL"),
            createBtn("Сегодня", "FILTER_TODAY"),
            createBtn("Неделя", "FILTER_WEEK"),
            createBtn("⚠️", "FILTER_OVERDUE")
        ));
        rows.add(List.of(
            createBtn("🔴 Высокий", "FILTER_PRIORITY_HIGH"),
            createBtn("🟡 Средний", "FILTER_PRIORITY_MEDIUM"),
            createBtn("🟢 Низкий", "FILTER_PRIORITY_LOW")
        ));
        markup.setKeyboard(rows);
        
        message.setReplyMarkup(markup);
        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing filter buttons", e);
        }
    }

    private void showStatistics(long chatId, long userId) {
        User user = userService.findById(userId).get();
        Map<String, Object> stats = statisticsService.getUserStatistics(user);

        long total = (long) stats.get("total");
        long completed = (long) stats.get("completed");
        long weekly = (long) stats.get("weekly");
        long daily = (long) stats.get("daily");
        double rate = (double) stats.get("rate");
        int streak = (int) stats.get("streak");

        String streakEmoji = getStreakEmoji(streak);
        String streakMessage = streak > 0 
            ? String.format("%s Серия дней без пропусков: *%d день(ей)*", streakEmoji, streak)
            : "💔 Серия дней: *0 дней*\n(Выполни задачу сегодня, чтобы начать серию!)";

        String message = String.format(
            "📊 *Твоя статистика:*\n\n" +
            "✅ Выполнено всего: *%d*\n" +
            "📅 Выполнено сегодня: *%d*\n" +
            "📈 Выполнено за неделю: *%d*\n" +
            "📝 Создано задач: *%d*\n" +
            "🎯 Процент успеха: *%.1f%%*\n\n" +
            "%s\n\n" +
            "%s",
            completed, daily, weekly, total, rate,
            getProgressBar(rate),
            streakMessage
        );

        sendMessage(chatId, message);
    }
    
    private String getStreakEmoji(int streak) {
        if (streak == 0) return "💔";
        if (streak < 3) return "🔥";
        if (streak < 7) return "🔥🔥";
        if (streak < 14) return "🔥🔥🔥";
        if (streak < 30) return "⭐";
        if (streak < 60) return "⭐⭐";
        return "⭐⭐⭐";
    }

    private String getProgressBar(double percentage) {
        int bars = (int) (percentage / 10);
        StringBuilder sb = new StringBuilder("Progress: [");
        for (int i = 0; i < 10; i++) {
            if (i < bars) sb.append("🔵");
            else sb.append("⚪");
        }
        sb.append(String.format("] %.0f%%", percentage));
        return sb.toString();
    }

    private void sendHelpMessage(long chatId) {
        String help = "📌 *Доступные команды:*\n\n" +
                "/newtask - Создать новую задачу\n" +
                "/tasks - Показать список активных задач\n" +
                "/edit - Редактировать задачу\n" +
                "/search [текст или #тег] - Поиск задач\n" +
                "/stats - Посмотреть статистику\n" +
                "/notifications - Настройки уведомлений\n" +
                "/cancel - Отменить текущее действие\n" +
                "/help - Показать это сообщение";
        sendMessage(chatId, help);
    }
    
    private void showNotificationsSettings(long chatId, long userId) {
        boolean enabled = userService.areNotificationsEnabled(userId);
        
        String status = enabled ? "✅ Включены" : "🔕 Выключены";
        String description = enabled 
            ? "Ты получаешь:\n• ☀️ Утренний список дел (9:00)\n• 📌 Напоминание о задачах (18:00)\n• 🌙 Вечерний отчёт (21:00)\n• ⏰ Напоминания о дедлайнах"
            : "Уведомления отключены. Ты не будешь получать автоматические напоминания.";
        
        String message = String.format("🔔 *Настройки уведомлений*\n\nСтатус: %s\n\n%s", status, description);
        
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        
        if (enabled) {
            rows.add(List.of(createBtn("🔕 Выключить", "NOTIF_OFF")));
        } else {
            rows.add(List.of(createBtn("✅ Включить", "NOTIF_ON")));
        }
        
        markup.setKeyboard(rows);
        
        SendMessage sendMessage = new SendMessage();
        sendMessage.setChatId(String.valueOf(chatId));
        sendMessage.setText(message);
        sendMessage.setParseMode("Markdown");
        sendMessage.setReplyMarkup(markup);
        
        try {
            execute(sendMessage);
        } catch (TelegramApiException e) {
            log.error("Error showing notifications settings", e);
            sendMessage(chatId, "Ошибка при отображении настроек уведомлений.");
        }
    }

    private void startNewTaskDialog(long chatId, long userId) {
        log.info("Starting new task dialog for userId: {}", userId);
        dialogService.resetDialog(userId);
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_TITLE);
        sendMessage(chatId, "Введите название задачи:");
    }

    private void processTaskTitle(long chatId, long userId, String title) {
        dialogService.addData(userId, "title", title);
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_DESCRIPTION);
        sendMessage(chatId, "Введите описание задачи (или напишите /skip):");
    }

    private void processTaskDescription(long chatId, long userId, String description) {
        if (!description.equals("/skip")) {
            dialogService.addData(userId, "description", description);
        }
        showPriorityKeyboard(chatId, userId);
    }

    private void showPriorityKeyboard(long chatId, long userId) {
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_PRIORITY);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Выберите приоритет:");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        for (TaskPriority priority : TaskPriority.values()) {
            InlineKeyboardButton button = new InlineKeyboardButton();
            button.setText(priority.getDisplayName());
            button.setCallbackData("PRIORITY_" + priority.name());
            List<InlineKeyboardButton> row = new ArrayList<>();
            row.add(button);
            rows.add(row);
        }
        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing priority keyboard", e);
        }
    }

    private void handleCallbackQuery(Update update) {
        String data = update.getCallbackQuery().getData();
        long chatId = update.getCallbackQuery().getMessage().getChatId();
        long userId = update.getCallbackQuery().getFrom().getId();

        // Регистрируем пользователя при нажатии кнопки (если ещё не зарегистрирован)
        userService.registerUser(userId,
                update.getCallbackQuery().getFrom().getFirstName(),
                update.getCallbackQuery().getFrom().getUserName());

        // Ответ на callback, чтобы убрать индикатор загрузки на кнопке
        try {
            AnswerCallbackQuery answer = new AnswerCallbackQuery(update.getCallbackQuery().getId());
            execute(answer);
        } catch (TelegramApiException e) {
            log.warn("Failed to answer callback query: {}", e.getMessage());
        }

        if (data.startsWith("REMINDER_")) {
            processReminderSelection(chatId, userId, Integer.parseInt(data.replace("REMINDER_", "")));
        } else if (data.startsWith("RECURRENCE_")) {
            processRecurrenceSelection(chatId, userId, data.replace("RECURRENCE_", ""));
        } else if (data.startsWith("PRIORITY_")) {
            processPrioritySelection(chatId, userId, data.replace("PRIORITY_", ""));
        } else if (data.startsWith("CATEGORY_")) {
            processCategorySelection(chatId, userId, data.replace("CATEGORY_", ""));
        } else if (data.startsWith("DONE_")) {
            processTaskDone(chatId, userId, Long.parseLong(data.replace("DONE_", "")));
        } else if (data.startsWith("DELETE_")) {
            processTaskDelete(chatId, userId, Long.parseLong(data.replace("DELETE_", "")));
        } else if (data.startsWith("FILTER_")) {
            showTaskList(chatId, userId, data.replace("FILTER_", ""));
        } else if (data.startsWith("EDIT_")) {
            String editData = data.replace("EDIT_", "");
            if (editData.matches("\\d+")) {
                // Это ID задачи
                processEditTaskSelection(chatId, userId, Long.parseLong(editData));
            } else if (editData.equals("SAVE")) {
                saveEditedTask(chatId, userId);
            } else if (editData.equals("CANCEL")) {
                dialogService.resetDialog(userId);
                sendMessage(chatId, "Редактирование отменено.");
            } else if (editData.startsWith("PRIORITY_")) {
                processEditPrioritySelection(chatId, userId, editData.replace("PRIORITY_", ""));
            } else if (editData.startsWith("CATEGORY_")) {
                processEditCategorySelection(chatId, userId, editData.replace("CATEGORY_", ""));
            } else if (editData.startsWith("REMIND_")) {
                processEditReminderSelection(chatId, userId, Integer.parseInt(editData.replace("REMIND_", "")));
            } else if (editData.startsWith("RECURRENCE_")) {
                processEditRecurrenceSelection(chatId, userId, editData.replace("RECURRENCE_", ""));
            }
        } else if (data.startsWith("EDIT_FIELD_")) {
            processEditFieldSelection(chatId, userId, data.replace("EDIT_FIELD_", ""));
        } else if (data.startsWith("NOTIF_")) {
            String action = data.replace("NOTIF_", "");
            if (action.equals("ON")) {
                userService.toggleNotifications(userId, true);
                sendMessage(chatId, "✅ Уведомления включены!\n\nТеперь ты будешь получать:\n" +
                        "• ☀️ Утренний список дел (9:00)\n" +
                        "• 📌 Напоминание о незакрытых задачах (18:00)\n" +
                        "• 🌙 Вечерний отчёт (21:00)\n" +
                        "• ⏰ Напоминания о дедлайнах");
            } else if (action.equals("OFF")) {
                userService.toggleNotifications(userId, false);
                sendMessage(chatId, "🔕 Уведомления выключены.\n\nИспользуй /notifications чтобы включить их снова.");
            }
        }
    }

    private void processReminderSelection(long chatId, long userId, int minutes) {
        log.info("Processing reminder selection: {} minutes for userId: {}", minutes, userId);
        if (minutes > 0) {
            dialogService.addData(userId, "reminderMinutes", String.valueOf(minutes));
        }
        showRecurrenceKeyboard(chatId, userId);
    }

    private void showRecurrenceKeyboard(long chatId, long userId) {
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_RECURRENCE);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Как часто повторять задачу?");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        rows.add(List.of(createBtn("Один раз", "RECURRENCE_NONE")));
        rows.add(List.of(createBtn("Ежедневно", "RECURRENCE_DAILY"), createBtn("Еженедельно", "RECURRENCE_WEEKLY")));
        rows.add(List.of(createBtn("Ежемесячно", "RECURRENCE_MONTHLY"), createBtn("По будням", "RECURRENCE_WEEKDAYS")));

        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing recurrence keyboard", e);
        }
    }

    private void processRecurrenceSelection(long chatId, long userId, String recurrence) {
        log.info("Processing recurrence selection: {} for userId: {}", recurrence, userId);
        if (!recurrence.equals("NONE")) {
            dialogService.addData(userId, "recurrence", recurrence);
        }
        saveTaskAndFinish(chatId, userId);
    }

    private void processTaskDone(long chatId, long userId, Long taskId) {
        taskService.completeTask(taskId);
        sendMessage(chatId, "✅ Задача выполнена!");
        showTaskList(chatId, userId); // Показываем обновленный список
    }

    private void processTaskDelete(long chatId, long userId, Long taskId) {
        taskService.deleteTask(taskId);
        sendMessage(chatId, "❌ Задача удалена.");
        showTaskList(chatId, userId); // Показываем обновленный список
    }

    private void processPrioritySelection(long chatId, long userId, String priorityInput) {
        log.info("Processing priority selection: {} for userId: {}", priorityInput, userId);
        String priorityName = null;
        String normInput = priorityInput.trim();
        String normInputLetters = normInput.replaceAll("[^\\p{L}\\s]", "");
        for (TaskPriority p : TaskPriority.values()) {
            String display = p.getDisplayName();
            String displayLetters = display.replaceAll("[^\\p{L}\\s]", "");
            if (p.name().equalsIgnoreCase(normInput)
                    || display.equalsIgnoreCase(normInput)
                    || displayLetters.equalsIgnoreCase(normInputLetters)) {
                priorityName = p.name();
                break;
            }
        }

        if (priorityName == null) {
            sendMessage(chatId, "Пожалуйста, выберите приоритет из списка выше или напишите один из вариантов (Низкий, Средний, Высокий):");
            return;
        }

        dialogService.addData(userId, "priority", priorityName);
        showCategoryKeyboard(chatId, userId);
    }

    private void showCategoryKeyboard(long chatId, long userId) {
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_CATEGORY);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Выберите категорию:");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        for (Category category : categoryService.getAllCategories()) {
            InlineKeyboardButton button = new InlineKeyboardButton();
            button.setText(category.getName());
            button.setCallbackData("CATEGORY_" + category.getName());
            List<InlineKeyboardButton> row = new ArrayList<>();
            row.add(button);
            rows.add(row);
        }
        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing category keyboard", e);
        }
    }

    private void processCategorySelection(long chatId, long userId, String categoryInput) {
        log.info("Processing category selection: {} for userId: {}", categoryInput, userId);
        Optional<Category> category = categoryService.findByName(categoryInput);
        if (category.isEmpty()) {
            // Пытаемся найти без учета регистра
            category = categoryService.getAllCategories().stream()
                    .filter(c -> c.getName().equalsIgnoreCase(categoryInput))
                    .findFirst();
        }

        if (category.isEmpty()) {
            sendMessage(chatId, "Такой категории нет. Пожалуйста, выберите из списка выше или напишите название категории:");
            return;
        }

        dialogService.addData(userId, "category", category.get().getName());
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_DUE_DATE);
        sendMessage(chatId, "Введите дату дедлайна в формате ГГГГ-ММ-ДД ЧЧ:ММ (или напишите /skip):");
    }

    private void processTaskDueDate(long chatId, long userId, String dateStr) {
        log.info("Processing due date selection: {} for userId: {}", dateStr, userId);
        if (!dateStr.equals("/skip")) {
            try {
                String isoDate = dateStr.replace(" ", "T") + ":00";
                LocalDateTime.parse(isoDate);
                dialogService.addData(userId, "dueDate", isoDate);
                showReminderKeyboard(chatId, userId);
            } catch (DateTimeParseException e) {
                sendMessage(chatId, "Неверный формат даты. Попробуйте еще раз или напишите /skip:");
            }
        } else {
            saveTaskAndFinish(chatId, userId);
        }
    }

    private void showReminderKeyboard(long chatId, long userId) {
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_TASK_REMINDER_TIME);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("За сколько времени до дедлайна напомнить?");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        rows.add(List.of(createBtn("15 мин", "REMINDER_15"), createBtn("30 мин", "REMINDER_30")));
        rows.add(List.of(createBtn("1 час", "REMINDER_60"), createBtn("2 часа", "REMINDER_120")));
        rows.add(List.of(createBtn("1 день", "REMINDER_1440"), createBtn("Без напоминания", "REMINDER_0")));

        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing reminder keyboard", e);
        }
    }

    private InlineKeyboardButton createBtn(String text, String data) {
        InlineKeyboardButton btn = new InlineKeyboardButton();
        btn.setText(text);
        btn.setCallbackData(data);
        return btn;
    }

    private void saveTaskAndFinish(long chatId, long userId) {
        log.info("Starting saveTaskAndFinish for userId: {}", userId);
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isEmpty()) {
            log.error("No dialog found for userId: {}", userId);
            sendMessage(chatId, "Ошибка: данные диалога не найдены. Попробуйте создать задачу заново.");
            return;
        }
        UserDialog dialog = dialogOpt.get();
        User user = userService.findById(userId).orElse(null);
        if (user == null) {
            log.error("No user found for userId: {}", userId);
            sendMessage(chatId, "Ошибка: пользователь не найден.");
            return;
        }

        try {
            log.info("Dialog data for saving: {}", dialog.getData());
            
            String title = dialog.getData().get("title");
            if (title == null || title.isEmpty()) {
                sendMessage(chatId, "Ошибка: Название задачи не может быть пустым.");
                return;
            }
            if (title.length() > 255) {
                log.warn("Title length {} exceeds 255 for userId: {}. It will be truncated.", title.length(), userId);
                title = title.substring(0, 255);
            }

            LocalDateTime dueDate = dialog.getData().containsKey("dueDate") 
                ? LocalDateTime.parse(dialog.getData().get("dueDate")) 
                : null;

            LocalDateTime reminderDate = null;
            if (dueDate != null && dialog.getData().containsKey("reminderMinutes")) {
                int minutes = 0;
                try {
                    minutes = Integer.parseInt(dialog.getData().get("reminderMinutes"));
                } catch (NumberFormatException nfe) {
                    log.warn("Invalid reminderMinutes '{}' for userId: {}. Ignoring reminder.", dialog.getData().get("reminderMinutes"), userId);
                    minutes = 0;
                }
                reminderDate = dueDate.minusMinutes(minutes);
            }

            RecurrenceType recurrenceType = RecurrenceType.NONE;
            if (dialog.getData().containsKey("recurrence")) {
                String recurrenceRaw = dialog.getData().get("recurrence");
                try {
                    recurrenceType = RecurrenceType.valueOf(recurrenceRaw.trim().toUpperCase());
                } catch (IllegalArgumentException ex) {
                    log.warn("Unknown recurrence value '{}' for userId: {}. Fallback to NONE", recurrenceRaw, userId);
                    recurrenceType = RecurrenceType.NONE;
                }
            }

            TaskPriority priority = TaskPriority.MEDIUM;
            if (dialog.getData().containsKey("priority")) {
                String priorityRaw = dialog.getData().get("priority");
                try {
                    priority = TaskPriority.valueOf(priorityRaw.trim().toUpperCase());
                } catch (IllegalArgumentException ex) {
                    log.warn("Unknown priority value '{}' for userId: {}. Fallback to MEDIUM", priorityRaw, userId);
                    priority = TaskPriority.MEDIUM;
                }
            }

            String categoryStr = dialog.getData().get("category");
            Category category = null;
            if (categoryStr != null && !categoryStr.isBlank()) {
                category = categoryService.findByName(categoryStr).orElse(null);
                if (category == null) {
                    log.warn("Category '{}' not found for userId: {}. Saving task without category.", categoryStr, userId);
                }
            }

            Task task = Task.builder()
                    .user(user)
                    .title(title)
                    .description(normalizeDescription(dialog.getData().get("description")))
                    .priority(priority)
                    .category(category)
                    .dueDate(dueDate)
                    .reminderDate(reminderDate)
                    .recurrenceType(recurrenceType)
                    .status(TaskStatus.PENDING)
                    .build();

            taskService.createTask(task);
            sendMessage(chatId, "✅ Задача успешно создана!");
            log.info("Task successfully created for userId: {}", userId);
            try {
                dialogService.resetDialog(userId);
            } catch (Exception resetEx) {
                log.warn("Failed to reset dialog for userId: {} after task creation. Dialog will be recreated on next action.", userId, resetEx);
            }
        } catch (Exception e) {
            log.error("Error saving task for userId: {}", userId, e);
            try {
                String rawTitle = dialog.getData().get("title");
                String titleFallback = rawTitle != null && !rawTitle.isEmpty() ? rawTitle : "Задача";
                Task minimal = Task.builder()
                        .user(user)
                        .title(titleFallback.length() > 255 ? titleFallback.substring(0, 255) : titleFallback)
                        .status(TaskStatus.PENDING)
                        .priority(TaskPriority.MEDIUM)
                        .recurrenceType(RecurrenceType.NONE)
                        .build();
                taskService.createTask(minimal);
                sendMessage(chatId, "✅ Задача сохранена в упрощённом виде. Вы можете отредактировать её позже через /edit.");
                log.info("Minimal task saved for userId: {}", userId);
            } catch (Exception fallbackEx) {
                log.error("Fallback save also failed for userId: {}", userId, fallbackEx);
                sendMessage(chatId, "Произошла ошибка при сохранении задачи. Пожалуйста, попробуйте еще раз.");
            }
        }
    }

    private String escapeMarkdown(String text) {
        if (text == null) return "";
        return text.replace("_", "\\_")
                .replace("*", "\\*")
                .replace("[", "\\[")
                .replace("`", "\\`")
                .replace("#", "\\#");
    }

    private String normalizeDescription(String desc) {
        if (desc == null) return null;
        if (desc.length() > 1000) {
            log.warn("Description length {} exceeds 1000. It will be truncated.", desc.length());
            return desc.substring(0, 1000);
        }
        return desc;
    }

    private void sendMessage(long chatId, String text) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText(text);
        message.setParseMode("Markdown"); // Включаем Markdown по умолчанию
        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error sending message", e);
        }
    }

    // ========== МЕТОДЫ РЕДАКТИРОВАНИЯ ЗАДАЧ ==========
    
    private void startEditTaskDialog(long chatId, long userId) {
        User user = userService.findById(userId).orElse(null);
        if (user == null) {
            sendMessage(chatId, "Ошибка: пользователь не найден.");
            return;
        }
        
        List<Task> activeTasks = taskService.getActiveTasks(user);
        if (activeTasks.isEmpty()) {
            sendMessage(chatId, "У вас нет активных задач для редактирования.");
            return;
        }
        
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_TASK_SELECTION);
        
        StringBuilder sb = new StringBuilder("✏️ *Выберите задачу для редактирования:*\n\n");
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        
        for (Task task : activeTasks) {
            sb.append(String.format("*%s*\n", escapeMarkdown(task.getTitle())));
            if (task.getDueDate() != null) {
                sb.append("📅 ").append(task.getDueDate().toString().replace("T", " ")).append("\n");
            }
            sb.append("----------------------------\n");
            
            rows.add(List.of(createBtn("✏️ Редактировать", "EDIT_" + task.getId())));
        }
        
        markup.setKeyboard(rows);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText(sb.toString());
        message.setParseMode("Markdown");
        message.setReplyMarkup(markup);
        
        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing edit task list", e);
            sendMessage(chatId, "Ошибка при выводе списка задач.");
        }
    }
    
    private void processEditTaskSelection(long chatId, long userId, Long taskId) {
        Optional<Task> taskOpt = taskService.getTaskById(taskId);
        if (taskOpt.isEmpty()) {
            sendMessage(chatId, "Задача не найдена.");
            return;
        }
        
        Task task = taskOpt.get();
        // Проверяем, что задача принадлежит пользователю
        if (!task.getUser().getTelegramId().equals(userId)) {
            sendMessage(chatId, "У вас нет доступа к этой задаче.");
            return;
        }
        
        // Сохраняем ID задачи в диалоге
        dialogService.addData(userId, "editTaskId", String.valueOf(taskId));
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        
        // Показываем текущие данные задачи и кнопки выбора поля
        StringBuilder sb = new StringBuilder("✏️ *Редактирование задачи:*\n\n");
        sb.append(String.format("*Название:* %s\n", escapeMarkdown(task.getTitle())));
        sb.append(String.format("*Описание:* %s\n", 
            task.getDescription() != null ? escapeMarkdown(task.getDescription()) : "Нет"));
        sb.append(String.format("*Приоритет:* %s\n", task.getPriority().getDisplayName()));
        sb.append(String.format("*Категория:* %s\n", 
            task.getCategory() != null ? escapeMarkdown(task.getCategory().getName()) : "Нет"));
        sb.append(String.format("*Дедлайн:* %s\n", 
            task.getDueDate() != null ? task.getDueDate().toString().replace("T", " ") : "Нет"));
        if (task.getRecurrenceType() != null && task.getRecurrenceType() != RecurrenceType.NONE) {
            sb.append(String.format("*Повтор:* %s\n", task.getRecurrenceType().getDisplayName()));
        }
        sb.append("\n*Что хотите изменить?*");
        
        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        
        rows.add(List.of(createBtn("📝 Название", "EDIT_FIELD_TITLE")));
        rows.add(List.of(createBtn("📄 Описание", "EDIT_FIELD_DESCRIPTION")));
        rows.add(List.of(createBtn("🔴 Приоритет", "EDIT_FIELD_PRIORITY")));
        rows.add(List.of(createBtn("📁 Категория", "EDIT_FIELD_CATEGORY")));
        rows.add(List.of(createBtn("📅 Дедлайн", "EDIT_FIELD_DUE_DATE")));
        rows.add(List.of(createBtn("⏰ Напоминание", "EDIT_FIELD_REMINDER")));
        rows.add(List.of(createBtn("♻️ Повтор", "EDIT_FIELD_RECURRENCE")));
        rows.add(List.of(createBtn("✅ Сохранить", "EDIT_SAVE"), createBtn("❌ Отмена", "EDIT_CANCEL")));
        
        markup.setKeyboard(rows);
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText(sb.toString());
        message.setParseMode("Markdown");
        message.setReplyMarkup(markup);
        
        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing edit field selection", e);
            sendMessage(chatId, "Ошибка при отображении меню редактирования.");
        }
    }
    
    private void processEditFieldSelection(long chatId, long userId, String field) {
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isEmpty() || !dialogOpt.get().getData().containsKey("editTaskId")) {
            sendMessage(chatId, "Ошибка: данные редактирования не найдены.");
            return;
        }
        
        Long taskId = Long.parseLong(dialogOpt.get().getData().get("editTaskId"));
        Optional<Task> taskOpt = taskService.getTaskById(taskId);
        if (taskOpt.isEmpty()) {
            sendMessage(chatId, "Задача не найдена.");
            return;
        }
        
        Task task = taskOpt.get();
        
        switch (field) {
            case "TITLE" -> {
                dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_TASK_TITLE);
                sendMessage(chatId, String.format("Текущее название: *%s*\n\nВведите новое название:", escapeMarkdown(task.getTitle())));
            }
            case "DESCRIPTION" -> {
                dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_TASK_DESCRIPTION);
                String currentDesc = task.getDescription() != null ? escapeMarkdown(task.getDescription()) : "Нет";
                sendMessage(chatId, String.format("Текущее описание: *%s*\n\nВведите новое описание (или /skip для удаления):", currentDesc));
            }
            case "PRIORITY" -> {
                showEditPriorityKeyboard(chatId, userId);
            }
            case "CATEGORY" -> {
                showEditCategoryKeyboard(chatId, userId);
            }
            case "DUE_DATE" -> {
                dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_TASK_DUE_DATE);
                String currentDate = task.getDueDate() != null ? task.getDueDate().toString().replace("T", " ") : "Нет";
                sendMessage(chatId, String.format("Текущий дедлайн: *%s*\n\nВведите новую дату в формате ГГГГ-ММ-ДД ЧЧ:ММ (или /skip для удаления):", currentDate));
            }
            case "REMINDER" -> {
                showEditReminderKeyboard(chatId, userId);
            }
            case "RECURRENCE" -> {
                showEditRecurrenceKeyboard(chatId, userId);
            }
            case "SAVE" -> {
                saveEditedTask(chatId, userId);
            }
            case "CANCEL" -> {
                dialogService.resetDialog(userId);
                sendMessage(chatId, "Редактирование отменено.");
            }
        }
    }
    
    private void processEditTaskTitle(long chatId, long userId, String title) {
        dialogService.addData(userId, "editTitle", title);
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        sendMessage(chatId, "✅ Название обновлено! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        // Показываем меню выбора поля снова
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
            processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
        }
    }
    
    private void processEditTaskDescription(long chatId, long userId, String description) {
        if (!description.equals("/skip")) {
            dialogService.addData(userId, "editDescription", description);
        } else {
            dialogService.addData(userId, "editDescription", "");
        }
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        sendMessage(chatId, "✅ Описание обновлено! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        // Показываем меню выбора поля снова
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
            processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
        }
    }
    
    private void processEditTaskDueDate(long chatId, long userId, String dateStr) {
        if (!dateStr.equals("/skip")) {
            try {
                String isoDate = dateStr.replace(" ", "T") + ":00";
                LocalDateTime.parse(isoDate);
                dialogService.addData(userId, "editDueDate", isoDate);
                dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
                sendMessage(chatId, "✅ Дедлайн обновлен! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
                // Показываем меню выбора поля снова
                Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
                if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
                    processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
                }
            } catch (DateTimeParseException e) {
                sendMessage(chatId, "Неверный формат даты. Попробуйте еще раз или напишите /skip:");
            }
        } else {
            dialogService.addData(userId, "editDueDate", "");
            dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
            sendMessage(chatId, "✅ Дедлайн удален! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
            Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
            if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
                processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
            }
        }
    }
    
    private void showEditPriorityKeyboard(long chatId, long userId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Выберите новый приоритет:");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        for (TaskPriority priority : TaskPriority.values()) {
            InlineKeyboardButton button = new InlineKeyboardButton();
            button.setText(priority.getDisplayName());
            button.setCallbackData("EDIT_PRIORITY_" + priority.name());
            List<InlineKeyboardButton> row = new ArrayList<>();
            row.add(button);
            rows.add(row);
        }
        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing edit priority keyboard", e);
        }
    }
    
    private void showEditCategoryKeyboard(long chatId, long userId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Выберите новую категорию:");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        for (Category category : categoryService.getAllCategories()) {
            InlineKeyboardButton button = new InlineKeyboardButton();
            button.setText(category.getName());
            button.setCallbackData("EDIT_CATEGORY_" + category.getName());
            List<InlineKeyboardButton> row = new ArrayList<>();
            row.add(button);
            rows.add(row);
        }
        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing edit category keyboard", e);
        }
    }
    
    private void showEditReminderKeyboard(long chatId, long userId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("За сколько времени до дедлайна напомнить?");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        rows.add(List.of(createBtn("15 мин", "EDIT_REMIND_15"), createBtn("30 мин", "EDIT_REMIND_30")));
        rows.add(List.of(createBtn("1 час", "EDIT_REMIND_60"), createBtn("2 часа", "EDIT_REMIND_120")));
        rows.add(List.of(createBtn("1 день", "EDIT_REMIND_1440"), createBtn("Без напоминания", "EDIT_REMIND_0")));

        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing edit reminder keyboard", e);
        }
    }
    
    private void showEditRecurrenceKeyboard(long chatId, long userId) {
        SendMessage message = new SendMessage();
        message.setChatId(String.valueOf(chatId));
        message.setText("Как часто повторять задачу?");

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();

        rows.add(List.of(createBtn("Один раз", "EDIT_RECURRENCE_NONE")));
        rows.add(List.of(createBtn("Ежедневно", "EDIT_RECURRENCE_DAILY"), createBtn("Еженедельно", "EDIT_RECURRENCE_WEEKLY")));
        rows.add(List.of(createBtn("Ежемесячно", "EDIT_RECURRENCE_MONTHLY"), createBtn("По будням", "EDIT_RECURRENCE_WEEKDAYS")));

        markup.setKeyboard(rows);
        message.setReplyMarkup(markup);

        try {
            execute(message);
        } catch (TelegramApiException e) {
            log.error("Error showing edit recurrence keyboard", e);
        }
    }
    
    private void processEditPrioritySelection(long chatId, long userId, String priority) {
        dialogService.addData(userId, "editPriority", priority);
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        sendMessage(chatId, "✅ Приоритет обновлен! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        // Показываем меню выбора поля снова
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
            processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
        }
    }
    
    private void processEditCategorySelection(long chatId, long userId, String categoryName) {
        dialogService.addData(userId, "editCategory", categoryName);
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        sendMessage(chatId, "✅ Категория обновлена! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        // Показываем меню выбора поля снова
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
            processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
        }
    }
    
    private void processEditReminderSelection(long chatId, long userId, int minutes) {
        dialogService.addData(userId, "editReminderMinutes", String.valueOf(minutes));
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        if (minutes > 0) {
            sendMessage(chatId, "✅ Напоминание установлено! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        } else {
            sendMessage(chatId, "✅ Напоминание удалено! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        }
        // Показываем меню выбора поля снова
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
            processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
        }
    }
    
    private void processEditRecurrenceSelection(long chatId, long userId, String recurrence) {
        if (!recurrence.equals("NONE")) {
            dialogService.addData(userId, "editRecurrence", recurrence);
        } else {
            dialogService.addData(userId, "editRecurrence", "NONE");
        }
        dialogService.setDialogState(userId, DialogState.WAITING_FOR_EDIT_FIELD_SELECTION);
        sendMessage(chatId, "✅ Повтор обновлен! Что еще хотите изменить? (или нажмите 'Сохранить' в меню выше)");
        // Показываем меню выбора поля снова
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isPresent() && dialogOpt.get().getData().containsKey("editTaskId")) {
            processEditTaskSelection(chatId, userId, Long.parseLong(dialogOpt.get().getData().get("editTaskId")));
        }
    }
    
    private void saveEditedTask(long chatId, long userId) {
        Optional<UserDialog> dialogOpt = dialogService.getDialog(userId);
        if (dialogOpt.isEmpty() || !dialogOpt.get().getData().containsKey("editTaskId")) {
            sendMessage(chatId, "Ошибка: данные редактирования не найдены.");
            return;
        }
        
        UserDialog dialog = dialogOpt.get();
        Long taskId = Long.parseLong(dialog.getData().get("editTaskId"));
        Optional<Task> taskOpt = taskService.getTaskById(taskId);
        
        if (taskOpt.isEmpty()) {
            sendMessage(chatId, "Задача не найдена.");
            dialogService.resetDialog(userId);
            return;
        }
        
        Task existingTask = taskOpt.get();
        
        try {
            Task.TaskBuilder builder = Task.builder()
                    .id(existingTask.getId())
                    .user(existingTask.getUser())
                    .status(existingTask.getStatus())
                    .createdAt(existingTask.getCreatedAt());
            
            // Обновляем только измененные поля
            if (dialog.getData().containsKey("editTitle")) {
                builder.title(dialog.getData().get("editTitle"));
            } else {
                builder.title(existingTask.getTitle());
            }
            
            if (dialog.getData().containsKey("editDescription")) {
                String desc = dialog.getData().get("editDescription");
                builder.description(desc.isEmpty() ? null : desc);
            } else {
                builder.description(existingTask.getDescription());
            }
            
            if (dialog.getData().containsKey("editPriority")) {
                builder.priority(TaskPriority.valueOf(dialog.getData().get("editPriority")));
            } else {
                builder.priority(existingTask.getPriority());
            }
            
            if (dialog.getData().containsKey("editCategory")) {
                String categoryName = dialog.getData().get("editCategory");
                builder.category(categoryService.findByName(categoryName).orElse(null));
            } else {
                builder.category(existingTask.getCategory());
            }
            
            if (dialog.getData().containsKey("editDueDate")) {
                String dueDateStr = dialog.getData().get("editDueDate");
                LocalDateTime dueDate = dueDateStr.isEmpty() ? null : LocalDateTime.parse(dueDateStr);
                builder.dueDate(dueDate);
                
                // Обновляем напоминание, если оно было изменено
                if (dialog.getData().containsKey("editReminderMinutes")) {
                    int minutes = Integer.parseInt(dialog.getData().get("editReminderMinutes"));
                    builder.reminderDate(minutes > 0 && dueDate != null ? dueDate.minusMinutes(minutes) : null);
                } else if (dueDate != null && existingTask.getReminderDate() != null) {
                    // Сохраняем старое напоминание, если дедлайн не изменился
                    builder.reminderDate(existingTask.getReminderDate());
                } else {
                    builder.reminderDate(null);
                }
            } else {
                builder.dueDate(existingTask.getDueDate());
                builder.reminderDate(existingTask.getReminderDate());
            }
            
            if (dialog.getData().containsKey("editRecurrence")) {
                builder.recurrenceType(RecurrenceType.valueOf(dialog.getData().get("editRecurrence")));
            } else {
                builder.recurrenceType(existingTask.getRecurrenceType());
            }
            
            Task updatedTask = builder.build();
            taskService.updateTask(taskId, updatedTask);
            
            dialogService.resetDialog(userId);
            sendMessage(chatId, "✅ Задача успешно обновлена!");
            
        } catch (Exception e) {
            log.error("Error saving edited task", e);
            sendMessage(chatId, "Произошла ошибка при сохранении изменений. Пожалуйста, попробуйте еще раз.");
        }
    }

    private void sendWelcomeMessage(long chatId, long userId) {
        String firstName = userService.findById(userId)
                .map(User::getFirstName)
                .orElse("Друг");
        
        String welcome = "Привет, " + firstName + "! 👋\n\n" +
                "Я — твой персональный менеджер задач. Помогу тебе ничего не забыть и достичь твоих целей.\n\n" +
                "🚀 *С чего начнем?*\n" +
                "• Чтобы создать задачу, нажми /newtask\n" +
                "• Чтобы увидеть свои дела, нажми /tasks\n" +
                "• Чтобы узнать, как идут дела, нажми /stats\n\n" +
                "Нужна помощь? Жми /help";
        
        sendMessage(chatId, welcome);
    }
}
