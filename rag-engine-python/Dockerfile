FROM python:3.12-slim

WORKDIR /app
COPY rag-engine-python/requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt

COPY rag-engine-python/ ./
COPY sample-corpus/ /app/sample-corpus/

ENV RAG_ENGINE_PORT=8001
ENV RAG_INDEX_DB=/app/data/rag_index.db
EXPOSE 8001

CMD ["python", "app.py"]
