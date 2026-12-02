package dev.bpmcrafters.processengineapi.adapter.operaton.embedded.task.completion

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.adapter.operaton.common.task.ExternalTaskCommandExecutor
import dev.bpmcrafters.processengineapi.adapter.operaton.common.threading.withThreadContextClassLoader
import dev.bpmcrafters.processengineapi.adapter.operaton.embedded.shared.EngineCommandExecutor
import dev.bpmcrafters.processengineapi.impl.task.SubscriptionRepository
import dev.bpmcrafters.processengineapi.task.*
import io.github.oshai.kotlinlogging.KotlinLogging
import org.operaton.bpm.engine.ExternalTaskService
import org.operaton.bpm.engine.exception.NotFoundException
import java.util.concurrent.CompletableFuture

private val logger = KotlinLogging.logger {}

/**
 * Strategy for completing external tasks using Operaton externalTaskService Java API.
 */
class OperatonServiceTaskCompletionApiImpl(
  private val workerId: String,
  private val externalTaskService: ExternalTaskService,
  private val subscriptionRepository: SubscriptionRepository,
  private val failureRetrySupplier: FailureRetrySupplier,
  private val commandExecutor: EngineCommandExecutor
) : ServiceTaskCompletionApi {

  private val externalTaskCommandExecutor = ExternalTaskCommandExecutor(subscriptionRepository) { failure, _ ->
    failure is NotFoundException
  }

  override fun completeTask(cmd: CompleteTaskCmd): CompletableFuture<Empty> {

    logger.debug { "PROCESS-ENGINE-OPERATON-EMBEDDED-006: completing service task ${cmd.taskId}." }
    return commandExecutor.execute {
      val variables = cmd.get()
      externalTaskCommandExecutor.execute(cmd.taskId) {
        externalTaskService.complete(
          cmd.taskId,
          workerId,
          variables
        )
      }
      subscriptionRepository.deactivateSubscriptionForTask(cmd.taskId)?.apply {
        withThreadContextClassLoader(termination) {
          termination.accept(TaskInformation(cmd.taskId, emptyMap()).withReason(TaskInformation.COMPLETE))
        }
        logger.debug { "PROCESS-ENGINE-OPERATON-EMBEDDED-007: successfully completed service task ${cmd.taskId}." }
      }
      Empty
    }
  }

  override fun completeTaskByError(cmd: CompleteTaskByErrorCmd): CompletableFuture<Empty> {
    logger.debug { "PROCESS-ENGINE-OPERATON-EMBEDDED-008: throwing error ${cmd.errorCode} in service task ${cmd.taskId}." }
    return commandExecutor.execute {
      val variables = cmd.get()
      externalTaskCommandExecutor.execute(cmd.taskId) {
        externalTaskService.handleBpmnError(
          cmd.taskId,
          workerId,
          cmd.errorCode,
          cmd.errorMessage,
          variables
        )
      }
      subscriptionRepository.deactivateSubscriptionForTask(cmd.taskId)?.apply {
        withThreadContextClassLoader(termination) {
          termination.accept(TaskInformation(cmd.taskId, emptyMap()).withReason(TaskInformation.COMPLETE))
        }
        logger.debug { "PROCESS-ENGINE-OPERATON-EMBEDDED-009: successfully thrown error in service task ${cmd.taskId}." }
      }
      Empty
    }
  }

  override fun failTask(cmd: FailTaskCmd): CompletableFuture<Empty> {
    logger.debug { "PROCESS-ENGINE-OPERATON-EMBEDDED-010: failing service task ${cmd.taskId}." }
    return commandExecutor.execute {
      val (retries, retryTimeoutInSeconds) = failureRetrySupplier.apply(cmd.taskId)
      val retryTimeoutInMillis = cmd.retryBackoff?.toMillis() ?: retryTimeoutInSeconds * 1000
      externalTaskCommandExecutor.execute(cmd.taskId) {
        externalTaskService.handleFailure(
          cmd.taskId,
          workerId,
          cmd.reason,
          cmd.errorDetails,
          cmd.retryCount ?: retries,
          retryTimeoutInMillis
        )
      }
      subscriptionRepository.deactivateSubscriptionForTask(cmd.taskId)?.apply {
        withThreadContextClassLoader(termination) {
          termination.accept(TaskInformation(cmd.taskId, emptyMap()).withReason(TaskInformation.COMPLETE))
        }
        logger.debug { "PROCESS-ENGINE-OPERATON-EMBEDDED-011: successfully failed service task ${cmd.taskId} handling." }
      }
      Empty
    }
  }
}
