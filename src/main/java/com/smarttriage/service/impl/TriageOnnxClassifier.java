package com.smarttriage.service.impl;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 纯本地 BGE-small-zh ONNX + 24 科室轻量分类头推理引擎。
 * 复用 src/main/resources/model/ 下的 bge-small-zh.onnx、vocab.txt 与 triage-head.json，
 * 实现零外部 API 依赖的深度语义分诊打分。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TriageOnnxClassifier {

    private static final int MAX_LEN = 64;

    private final ObjectMapper objectMapper;

    private OrtEnvironment env;
    private OrtSession session;
    private Map<String, Integer> vocab = Map.of();
    private int clsId = 101;
    private int sepId = 102;
    private int unkId = 100;

    private List<String> labels = List.of();
    private double[][] w1;
    private double[] b1;
    private double[][] w2;
    private double[] b2;
    private volatile boolean ready = false;

    @PostConstruct
    public void init() {
        try {
            ClassPathResource modelRes = new ClassPathResource("model/bge-small-zh.onnx");
            ClassPathResource vocabRes = new ClassPathResource("model/vocab.txt");
            ClassPathResource headRes = new ClassPathResource("model/triage-head.json");
            if (!modelRes.exists() || !vocabRes.exists() || !headRes.exists()) {
                log.info("未检测到完整 ONNX 模型资源，跳过本地向量分类器加载");
                return;
            }

            loadVocab(vocabRes.getInputStream());
            loadHead(headRes.getInputStream());

            byte[] modelBytes = modelRes.getInputStream().readAllBytes();
            this.env = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            opts.setIntraOpNumThreads(2);
            this.session = env.createSession(modelBytes, opts);
            this.ready = true;
            log.info("本地 BGE-ONNX 语义分诊模型加载成功: classes={}, vocabSize={}", labels.size(), vocab.size());
        } catch (Exception e) {
            log.warn("本地 BGE-ONNX 模型初始化失败，将降级为纯关键词 RAG: {}", e.getMessage());
            this.ready = false;
        }
    }

    @PreDestroy
    public void destroy() {
        try {
            if (session != null) session.close();
        } catch (Exception ignored) {
        }
    }

    public boolean isReady() {
        return ready;
    }

    /**
     * 对输入症状文本执行 ONNX 语义编码 + 两层 GELU 分类头预测，返回 科室名 -> Softmax 概率。
     */
    public Map<String, Double> predict(String text) {
        if (!ready || !StringUtils.hasText(text)) {
            return Map.of();
        }
        try {
            long[] inputIds = tokenize(text);
            int seqLen = inputIds.length;
            long[] attentionMask = new long[seqLen];
            long[] tokenTypeIds = new long[seqLen];
            Arrays.fill(attentionMask, 1L);

            long[] shape = new long[]{1, seqLen};
            Map<String, OnnxTensor> inputs = new LinkedHashMap<>();
            inputs.put("input_ids", OnnxTensor.createTensor(env, LongBuffer.wrap(inputIds), shape));
            inputs.put("attention_mask", OnnxTensor.createTensor(env, LongBuffer.wrap(attentionMask), shape));
            if (session.getInputNames().contains("token_type_ids")) {
                inputs.put("token_type_ids", OnnxTensor.createTensor(env, LongBuffer.wrap(tokenTypeIds), shape));
            }

            try (OrtSession.Result res = session.run(inputs)) {
                Object raw = res.get(0).getValue();
                float[] clsVec = extractClsVector(raw);
                if (clsVec == null || clsVec.length == 0) {
                    return Map.of();
                }
                double[] normVec = l2Normalize(clsVec);
                double[] logits = forwardHead(normVec);
                double[] probs = softmax(logits);

                Map<String, Double> result = new LinkedHashMap<>();
                for (int i = 0; i < labels.size() && i < probs.length; i++) {
                    result.put(labels.get(i), probs[i]);
                }
                return result;
            } finally {
                for (OnnxTensor t : inputs.values()) {
                    t.close();
                }
            }
        } catch (Exception e) {
            log.debug("ONNX 推理异常: {}", e.getMessage());
            return Map.of();
        }
    }

    private float[] extractClsVector(Object raw) {
        if (raw instanceof float[][][] arr3 && arr3.length > 0 && arr3[0].length > 0) {
            return arr3[0][0];
        }
        if (raw instanceof float[][] arr2 && arr2.length > 0) {
            return arr2[0];
        }
        return null;
    }

    private double[] l2Normalize(float[] vec) {
        double sumSq = 0.0;
        for (float v : vec) {
            sumSq += (double) v * v;
        }
        double norm = Math.sqrt(Math.max(sumSq, 1e-12));
        double[] out = new double[vec.length];
        for (int i = 0; i < vec.length; i++) {
            out[i] = vec[i] / norm;
        }
        return out;
    }

    private double[] forwardHead(double[] x) {
        int hidden = b1.length;
        double[] h = new double[hidden];
        for (int i = 0; i < hidden; i++) {
            double s = b1[i];
            double[] row = w1[i];
            for (int j = 0; j < x.length && j < row.length; j++) {
                s += row[j] * x[j];
            }
            h[i] = gelu(s);
        }
        int outDim = b2.length;
        double[] out = new double[outDim];
        for (int i = 0; i < outDim; i++) {
            double s = b2[i];
            double[] row = w2[i];
            for (int j = 0; j < hidden && j < row.length; j++) {
                s += row[j] * h[j];
            }
            out[i] = s;
        }
        return out;
    }

    private static double gelu(double x) {
        return 0.5 * x * (1.0 + Math.tanh(Math.sqrt(2.0 / Math.PI) * (x + 0.044715 * x * x * x)));
    }

    private static double[] softmax(double[] logits) {
        double max = Double.NEGATIVE_INFINITY;
        for (double v : logits) {
            if (v > max) max = v;
        }
        double sum = 0.0;
        double[] exps = new double[logits.length];
        for (int i = 0; i < logits.length; i++) {
            exps[i] = Math.exp(logits[i] - max);
            sum += exps[i];
        }
        for (int i = 0; i < exps.length; i++) {
            exps[i] /= sum;
        }
        return exps;
    }

    private long[] tokenize(String text) {
        List<Integer> ids = new ArrayList<>(MAX_LEN);
        ids.add(clsId);
        String lower = text.toLowerCase(Locale.ROOT).trim();
        StringBuilder asciiBuf = new StringBuilder();

        for (int i = 0; i < lower.length() && ids.size() < MAX_LEN - 1; i++) {
            char ch = lower.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                asciiBuf.append(ch);
                continue;
            }
            flushAsciiWordPiece(asciiBuf, ids);
            if (Character.isWhitespace(ch)) {
                continue;
            }
            String token = String.valueOf(ch);
            ids.add(vocab.getOrDefault(token, unkId));
        }
        flushAsciiWordPiece(asciiBuf, ids);
        if (ids.size() >= MAX_LEN) {
            ids = new ArrayList<>(ids.subList(0, MAX_LEN - 1));
        }
        ids.add(sepId);
        long[] arr = new long[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            arr[i] = ids.get(i);
        }
        return arr;
    }

    private void flushAsciiWordPiece(StringBuilder buf, List<Integer> ids) {
        if (buf.isEmpty() || ids.size() >= MAX_LEN - 1) {
            buf.setLength(0);
            return;
        }
        String word = buf.toString();
        buf.setLength(0);
        int start = 0;
        while (start < word.length() && ids.size() < MAX_LEN - 1) {
            int end = word.length();
            Integer matched = null;
            while (start < end) {
                String sub = word.substring(start, end);
                if (start > 0) sub = "##" + sub;
                Integer id = vocab.get(sub);
                if (id != null) {
                    matched = id;
                    break;
                }
                end--;
            }
            if (matched == null) {
                ids.add(unkId);
                break;
            }
            ids.add(matched);
            start = end;
        }
    }

    private void loadVocab(InputStream in) throws Exception {
        Map<String, Integer> map = new HashMap<>(25000);
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            int idx = 0;
            while ((line = br.readLine()) != null) {
                map.put(line, idx++);
            }
        }
        this.vocab = map;
        this.clsId = map.getOrDefault("[CLS]", 101);
        this.sepId = map.getOrDefault("[SEP]", 102);
        this.unkId = map.getOrDefault("[UNK]", 100);
    }

    private void loadHead(InputStream in) throws Exception {
        JsonNode root = objectMapper.readTree(in);
        List<String> lbls = new ArrayList<>();
        for (JsonNode n : root.get("labels")) {
            lbls.add(n.asText());
        }
        this.labels = lbls;
        this.w1 = toMatrix(root.get("w1"));
        this.b1 = toVector(root.get("b1"));
        this.w2 = toMatrix(root.get("w2"));
        this.b2 = toVector(root.get("b2"));
    }

    private static double[][] toMatrix(JsonNode node) {
        double[][] m = new double[node.size()][];
        for (int i = 0; i < node.size(); i++) {
            m[i] = toVector(node.get(i));
        }
        return m;
    }

    private static double[] toVector(JsonNode node) {
        double[] v = new double[node.size()];
        for (int i = 0; i < node.size(); i++) {
            v[i] = node.get(i).asDouble();
        }
        return v;
    }
}
