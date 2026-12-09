'use strict';

const os = require('os');
const { databaseManager } = require('../database/database');
const { queueManager } = require('./queue-manager');
const { cleanupManager } = require('./cleanup-manager');
const { getGuestLimitsSnapshot, getAdminSessionLimitsSnapshot, getServerStorageQuotaConfig } = require('../utils/guestLimits');
const { healthMonitor } = require('./health-monitor');
const { isAndroidAppMode } = require('../utils/androidBridge');

class AnalyticsService {
  constructor(options = {}) {
    this.db = options.db || databaseManager;
    this.queue = options.queue || queueManager;
    this.cleanup = options.cleanup || cleanupManager;
    this.concurrencyLock = options.concurrencyLock || null;
    this.startTime = Date.now();

    this._cachedStorageStats = null;
    this._storageCacheTime = 0;
  }

  setConcurrencyLock(lock) {
    this.concurrencyLock = lock;
  }

  formatBytes(bytes) {
    if (bytes === 0 || isNaN(bytes)) return '0 B';
    const k = 1024;
    const sizes = ['B', 'KB', 'MB', 'GB', 'TB'];
    const i = Math.floor(Math.log(bytes) / Math.log(k));
    return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + ' ' + sizes[i];
  }

  getDashboardStats() {
    const now = Date.now();
    const uptimeSec = Math.floor((now - this.startTime) / 1000);

    // 1. Server & System stats
    const mem = process.memoryUsage();
    const systemFree = os.freemem();
    const systemTotal = os.totalmem();
    let loadAvg = [0, 0, 0];
    try { loadAvg = os.loadavg(); } catch (e) {}

    const serverStats = {
      uptimeSeconds: uptimeSec,
      nodeVersion: process.version,
      platform: `${process.platform} (${process.arch})`,
      isTermux: Boolean(process.env.TERMUX_VERSION || process.env.PREFIX?.includes('com.termux')),
      isAndroidApp: isAndroidAppMode(),
      loadAverage: loadAvg,
      cpuCount: os.cpus() ? os.cpus().length : 1,
      processMemory: {
        rss: mem.rss,
        rssFormatted: this.formatBytes(mem.rss),
        heapUsed: mem.heapUsed,
        heapUsedFormatted: this.formatBytes(mem.heapUsed),
        heapTotal: mem.heapTotal,
        heapTotalFormatted: this.formatBytes(mem.heapTotal)
      },
      systemMemory: {
        freeBytes: systemFree,
        freeFormatted: this.formatBytes(systemFree),
        totalBytes: systemTotal,
        totalFormatted: this.formatBytes(systemTotal),
        usedPercent: Math.round(((systemTotal - systemFree) / systemTotal) * 100)
      },
      status: 'online'
    };

    // 2. Processing & Jobs summary from SQLite
    const summary = this.db.getAnalyticsSummary();
    const qStatus = this.queue.getStatus();

    const processingStats = {
      totalJobs: summary.jobs.total,
      completedJobs: summary.jobs.completed,
      failedJobs: summary.jobs.failed,
      cancelledJobs: summary.jobs.cancelled,
      interruptedJobs: summary.jobs.interrupted,
      currentlyProcessing: qStatus.activeCount,
      queuedJobs: qStatus.queuedCount,
      avgProcessingTimeSeconds: summary.jobs.avgDurationMs ? Math.round(summary.jobs.avgDurationMs / 1000) : 0,
      totalProcessedMediaSize: this.formatBytes(summary.totalBytesProcessed),
      recentErrors: summary.recentErrors
    };

    // 3. Queue & FFmpeg stats
    const ffmpegStats = {
      activeWorkers: qStatus.activeCount,
      maxConcurrency: qStatus.maxConcurrency,
      queueLength: qStatus.queuedCount,
      activeJobs: qStatus.activeJobs
    };

    // 4. Image Studio stats
    const imgSummary = summary.image || {};
    const isImageBusy = Boolean(this.concurrencyLock?.imageJob?.isProcessing);
    const imageStats = {
      engine: 'Sharp (libvips)',
      totalProcessed: imgSummary.completed || 0,
      failed: imgSummary.failed || 0,
      totalJobs: imgSummary.total || 0,
      totalBytes: imgSummary.totalBytes || 0,
      totalProcessedSize: this.formatBytes(imgSummary.totalBytes || 0),
      avgProcessingTimeSeconds: imgSummary.avgDurationMs ? parseFloat((imgSummary.avgDurationMs / 1000).toFixed(1)) : 0,
      isProcessing: isImageBusy,
      currentOperation: isImageBusy ? (this.concurrencyLock?.imageJob?.operation || 'processing') : 'Idle'
    };

    // 5. PDF Studio stats
    const pdfSummary = summary.pdf || {};
    const isPdfBusy = Boolean(this.concurrencyLock?.pdfJob?.isProcessing);
    const pdfStats = {
      engine: 'QPDF & Ghostscript',
      totalProcessed: pdfSummary.completed || 0,
      failed: pdfSummary.failed || 0,
      totalJobs: pdfSummary.total || 0,
      totalBytes: pdfSummary.totalBytes || 0,
      totalProcessedSize: this.formatBytes(pdfSummary.totalBytes || 0),
      avgProcessingTimeSeconds: pdfSummary.avgDurationMs ? parseFloat((pdfSummary.avgDurationMs / 1000).toFixed(1)) : 0,
      isProcessing: isPdfBusy,
      currentTool: isPdfBusy ? (this.concurrencyLock?.pdfJob?.tool || 'processing') : 'Idle'
    };

    // 6. Storage stats (cached for 15s)
    if (!this._cachedStorageStats || (now - this._storageCacheTime > 15000)) {
      this._cachedStorageStats = this.cleanup.getStorageStats();
      this._storageCacheTime = now;
    }

    return {
      timestamp: now,
      server: serverStats,
      processing: processingStats,
      ffmpeg: ffmpegStats,
      image: imageStats,
      pdf: pdfStats,
      storage: this._cachedStorageStats,
      storageQuota: getServerStorageQuotaConfig(),
      battery: healthMonitor._cachedBattery || { available: false, status: 'UNAVAILABLE' },
      guestLimits: getGuestLimitsSnapshot(),
      adminSessionLimits: getAdminSessionLimitsSnapshot()
    };
  }

  async getDashboardStatsAsync() {
    const now = Date.now();
    if (!this._cachedStorageStats || (now - this._storageCacheTime > 15000)) {
      this._cachedStorageStats = await this.cleanup.getStorageStatsAsync();
      this._storageCacheTime = now;
    }
    try {
      await healthMonitor.getBatteryStatusAsync();
    } catch (e) {}
    return this.getDashboardStats();
  }

  recordEvent(event) {
    this.db.recordAnalyticsEvent(event);
  }

  clearErrors() {
    return this.db.clearRecentErrors();
  }
}

const defaultAnalyticsService = new AnalyticsService();

module.exports = {
  AnalyticsService,
  analyticsService: defaultAnalyticsService
};
