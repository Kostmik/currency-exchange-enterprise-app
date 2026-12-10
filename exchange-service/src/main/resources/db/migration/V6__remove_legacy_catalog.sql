-- Сохраняем прежние записи, но исключаем каталог из новой предметной модели.
ALTER TABLE IF EXISTS author_idempotency RENAME TO legacy_author_idempotency;
ALTER TABLE IF EXISTS books RENAME TO legacy_books;
ALTER TABLE IF EXISTS authors RENAME TO legacy_authors;
