// AUTO-GENERATED FROM options.json - DO NOT EDIT DIRECTLY
// Run `npm run generate-options` to regenerate

import { Command } from 'commander';

/**
 * Register all CLI options on the given Commander program.
 */
export function registerCliOptions(program: Command): void {
  program.option('-o, --output-dir <value>', 'Directory where output files are written. Default: input file directory');
  program.option('-p, --password <value>', 'Password for encrypted PDF files');
  program.option('-f, --format <value>', 'Output formats (comma-separated). Values: json, text, html, pdf, markdown, tagged-pdf. Default: json. For HTML inside Markdown use --markdown-with-html. For image extraction control use --image-output.');
  program.option('-q, --quiet', 'Suppress console logging output');
  program.option('--content-safety-off <value>', 'Disable content safety filters. Values: all, hidden-text, off-page, tiny, hidden-ocg, background');
  program.option('--sanitize', 'Enable sensitive data sanitization. Replaces emails, phone numbers, IPs, credit cards, and URLs with placeholders');
  program.option('--keep-line-breaks', 'Preserve original line breaks in extracted text');
  program.option('--replace-invalid-chars <value>', 'Replacement character for invalid/unrecognized characters. Default: space');
  program.option('--use-struct-tree', 'Use PDF structure tree (tagged PDF) for reading order and semantic structure. Output quality depends on tag quality. Takes precedence over --hybrid: when both are set on a tagged PDF, the structure tree is used and the hybrid backend is not called');
  program.option('--table-method <value>', 'Table detection method. Values: default (border-based), cluster (border + cluster). Default: default');
  program.option('--reading-order <value>', 'Reading order algorithm. Values: off, xycut. Default: xycut, but with --use-struct-tree on a tagged PDF the order of the structure tree unless this option is set');
  program.option('--markdown-page-separator <value>', 'Separator between pages in Markdown output. Use %page-number% for page numbers. Default: none');
  program.option('--markdown-with-html', 'Allow HTML tags inside Markdown output for complex structures such as multi-row-span tables. Implies --format markdown.');
  program.option('--text-page-separator <value>', 'Separator between pages in text output. Use %page-number% for page numbers. Default: none');
  program.option('--html-page-separator <value>', 'Separator between pages in HTML output. Use %page-number% for page numbers. Default: none');
  program.option('--image-output <value>', 'Image output mode. Values: off (no images), embedded (Base64 data URIs), external (file references). Default: external');
  program.option('--image-format <value>', 'Output format for extracted images. Values: png, jpeg. Default: png');
  program.option('--image-dir <value>', 'Directory for extracted images (applies only with --image-output external)');
  program.option('--pages <value>', 'Pages to extract (e.g., "1,3,5-7"). Default: all pages');
  program.option('--include-header-footer', 'Include page headers and footers in output');
  program.option('--detect-strikethrough', 'Detect strikethrough text and wrap with ~~ in Markdown output or <del></del> tag in HTML output (experimental)');
  program.option('--hybrid <value>', 'Hybrid backend (requires a running server). Quick start: pip install "opendataloader-pdf[hybrid]" && opendataloader-pdf-hybrid --port 5002. For remote servers use --hybrid-url. Values: off (default), docling-fast. Ignored when --use-struct-tree is set on a tagged PDF (structure tree takes precedence)');
  program.option('--hybrid-mode <value>', 'Hybrid triage mode. Values: auto (default, dynamic triage), full (skip triage, all pages to backend)');
  program.option('--hybrid-url <value>', 'Hybrid backend server URL (overrides default)');
  program.option('--hybrid-timeout <value>', 'Hybrid backend request timeout in milliseconds (0 = use the backend\'s own default). Default: 0');
  program.option('--hybrid-chunk-size <value>', 'Maximum number of pages to send to the hybrid backend in a single request. Large documents are split into batches of this size; smaller values increase the number of backend requests (the full PDF is re-sent per batch). Default: 50');
  program.option('--hybrid-fallback', 'Opt in to Java fallback on hybrid backend error (default: disabled)');
  program.option('--to-stdout', 'Write output to stdout instead of files. Supports one format: text or markdown');
  program.option('--threads <value>', 'Number of worker threads for per-page processing. Default: 1 (sequential, stable). Values >1 (experimental) run pages in parallel for faster throughput; output may vary slightly on some PDFs. Capped at the number of available CPU cores. Applies to the native Java pipeline only; ignored in --hybrid mode');
  program.option('--image-resolution <value>', 'Set the rendering resolution for images in DPI. Higher values improve image quality but increase memory consumption; lower values reduce memory usage at the cost of detail. Accepts positive decimal DPI values (e.g., 144.0). Default: 144.0.');
  program.option('--space-ratio <value>', 'Set the ratio used to calculate the automatic space-insertion threshold (threshold = space-ratio * font size). If the horizontal gap between two adjacent symbols exceeds this threshold, an extra space is inserted to text value. Accepts decimals (e.g., 0.17). Default: 0.17');
  program.option('--sanitize-rules <value>', 'Path to a JSON file of sanitization rules. Only the rules of the file run, in place of the built-in rules. Turns on --sanitize');
  program.option('--include-links', 'Write the URI links of the PDF (http, https, mailto) as links in Markdown and HTML output. No links with --sanitize, or when the hybrid backend makes the text');
  program.option('--hybrid-availability-timeout <value>', 'Time in milliseconds that the availability check of the hybrid backend waits to connect, and then again for the answer. Raise it for a backend with a slow start, such as a serverless one. Default: 3000');
  program.option('--hybrid-triage-log', 'With --hybrid, write the triage decision of each page (Java or backend, the confidence, and the signals) to triage/<name>.json in the output folder');
  program.option('--filter-hidden-text <value>', 'Filter hidden (low-contrast) text via per-page rendering. Can also remove visible text: text on images, thin characters such as minus signs and dashes, and the OCR text of scanned pages. Values: on, off. Default: off (opt-in; expensive, runs as sequential post-processing). Applies to the native Java pipeline only; ignored with --hybrid and --use-struct-tree');
}
