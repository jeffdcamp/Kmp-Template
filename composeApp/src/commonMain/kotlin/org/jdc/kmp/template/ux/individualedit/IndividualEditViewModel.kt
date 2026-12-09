package org.jdc.kmp.template.ux.individualedit

import androidx.compose.material3.SelectableDates
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.icerock.moko.resources.StringResource
import dev.icerock.moko.resources.compose.stringResource
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.dbtools.kmp.commons.analytics.AnalyticEvent
import org.dbtools.kmp.commons.compose.dialog.DatePickerDialogUiState
import org.dbtools.kmp.commons.compose.dialog.DialogUiState
import org.dbtools.kmp.commons.compose.dialog.TimePickerDialogUiState
import org.dbtools.kmp.commons.compose.dialog.dismissDialog
import org.dbtools.kmp.commons.compose.navigation3.Navigation3Action
import org.dbtools.kmp.commons.compose.navigation3.ViewModelNavigation3
import org.dbtools.kmp.commons.compose.navigation3.ViewModelNavigation3Impl
import org.dbtools.kmp.commons.text.EmailUtil
import org.jdc.kmp.template.SharedResources
import org.jdc.kmp.template.analytics.Analytics
import org.jdc.kmp.template.cancel
import org.jdc.kmp.template.domain.Individual
import org.jdc.kmp.template.domain.inline.Email
import org.jdc.kmp.template.domain.inline.FirstName
import org.jdc.kmp.template.domain.inline.LastName
import org.jdc.kmp.template.domain.inline.Phone
import org.jdc.kmp.template.domain.type.IndividualType
import org.jdc.kmp.template.invalid_birth_date
import org.jdc.kmp.template.invalid_email
import org.jdc.kmp.template.model.repository.IndividualRepository
import org.jdc.kmp.template.ok
import org.jdc.kmp.template.required

class IndividualEditViewModel(
    private val individualRepository: IndividualRepository,
    analytics: Analytics,
    private val individualEditRoute: IndividualEditRoute
) : ViewModel(), ViewModelNavigation3 by ViewModelNavigation3Impl() {
    private val dialogUiStateMutableFlow = MutableStateFlow<DialogUiState<*>?>(null)
    val dialogUiStateFlow: StateFlow<DialogUiState<*>?> = dialogUiStateMutableFlow

    private val uiStateMutableFlow = MutableStateFlow<IndividualEditUiState>(IndividualEditUiState.Loading)
    val uiStateFlow: StateFlow<IndividualEditUiState> = uiStateMutableFlow

    // original individual (keeps fields that are not on the form, such as id and householdId, when saving)
    private var individual = Individual()

    init {
        analytics.logEvent(AnalyticEvent(Analytics.EVENT_EDIT_INDIVIDUAL))
        loadIndividual()
    }

    private fun loadIndividual() = viewModelScope.launch {
        individualEditRoute.individualId
            ?.let { individualRepository.getIndividual(it) }
            ?.let { individual = it }

        uiStateMutableFlow.value = IndividualEditUiState.Ready(individual.toFormFields())
    }

    private fun Individual.toFormFields(): IndividualEditFormFields = IndividualEditFormFields(
        firstName = firstName?.value.orEmpty(),
        lastName = lastName?.value.orEmpty(),
        phoneNumber = phone?.value.orEmpty(),
        email = email?.value.orEmpty(),
        birthDate = birthDate,
        alarmTime = alarmTime,
        individualType = individualType,
        available = available
    )

    /**
     * Current form fields, or null if the form has not loaded yet
     */
    private fun currentFormFields(): IndividualEditFormFields? {
        return (uiStateMutableFlow.value as? IndividualEditUiState.Ready)?.formFields
    }

    /**
     * Updates the form fields synchronously (must stay synchronous so text fields do not lose characters or jump the cursor)
     */
    private fun updateFormFields(block: (IndividualEditFormFields) -> IndividualEditFormFields) {
        uiStateMutableFlow.update { uiState ->
            if (uiState is IndividualEditUiState.Ready) uiState.copy(formFields = block(uiState.formFields)) else uiState
        }
    }

    fun onFirstNameChange(value: String) {
        updateFormFields { it.copy(firstName = value, firstNameError = null) }
    }

    fun onLastNameChange(value: String) {
        updateFormFields { it.copy(lastName = value) }
    }

    fun onPhoneChange(value: String) {
        updateFormFields { it.copy(phoneNumber = value) }
    }

    fun onEmailChange(value: String) {
        updateFormFields { it.copy(email = value, emailError = null) }
    }

    fun onBirthDateClick() {
        showBirthDate()
        updateFormFields { it.copy(birthDateError = null) }
    }

    fun onAlarmTimeClick() {
        showAlarmTime()
    }

    fun onIndividualTypeChange(value: IndividualType) {
        updateFormFields { it.copy(individualType = value, individualTypeError = null) }
    }

    fun onAvailableChange(value: Boolean) {
        updateFormFields { it.copy(available = value) }
    }

    fun onSaveClick() = viewModelScope.launch {
        if (!validateAllFields()) {
            return@launch
        }

        val formFields = currentFormFields() ?: return@launch

        individualRepository.saveIndividual(
            individual.copy(
                firstName = valueOrNull(formFields.firstName)?.let { FirstName(it) },
                lastName = valueOrNull(formFields.lastName)?.let { LastName(it) },
                phone = valueOrNull(formFields.phoneNumber)?.let { Phone(it) },
                email = valueOrNull(formFields.email)?.let { Email(it) },
                birthDate = formFields.birthDate,
                alarmTime = formFields.alarmTime,
                individualType = formFields.individualType,
                available = formFields.available
            )
        )

        navigate(Navigation3Action.Pop())
    }

    private fun valueOrNull(value: String): String? {
        return value.ifBlank {
            null
        }
    }

    /**
     * Sets (or clears) the error on every field
     *
     * @return true if all fields are valid
     */
    private fun validateAllFields(): Boolean {
        val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

        updateFormFields { formFields ->
            formFields.copy(
                firstNameError = SharedResources.strings.required.takeIf { formFields.firstName.isBlank() },
                emailError = SharedResources.strings.invalid_email.takeIf {
                    formFields.email.isNotBlank() && !EmailUtil.isValidEmailAddress(formFields.email)
                },
                birthDateError = SharedResources.strings.invalid_birth_date.takeIf {
                    formFields.birthDate != null && formFields.birthDate >= today
                },
                individualTypeError = SharedResources.strings.required.takeIf {
                    formFields.individualType == IndividualType.CHILD && formFields.lastName.isEmpty()
                }
            )
        }

        val formFields = currentFormFields() ?: return false
        return listOfNotNull(
            formFields.firstNameError,
            formFields.emailError,
            formFields.birthDateError,
            formFields.individualTypeError
        ).isEmpty()
    }

    private fun showBirthDate() {
        val todayMs = Clock.System.now().toEpochMilliseconds()

        dialogUiStateMutableFlow.value = DatePickerDialogUiState(
            localDate = currentFormFields()?.birthDate,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    return utcTimeMillis < todayMs
                }
            },
            onConfirm = { birthDate ->
                updateFormFields { it.copy(birthDate = birthDate) }
                dismissDialog(dialogUiStateMutableFlow)
            },
            onDismiss = { dismissDialog(dialogUiStateMutableFlow) },
            onDismissRequest = { dismissDialog(dialogUiStateMutableFlow) },
            confirmButtonText = { stringResource(SharedResources.strings.ok) },
            dismissButtonText = { stringResource(SharedResources.strings.cancel) }
        )
    }

    private fun showAlarmTime() {
        dialogUiStateMutableFlow.value = TimePickerDialogUiState(
            localTime = currentFormFields()?.alarmTime ?: Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).time,
            onConfirm = { alarmTime ->
                updateFormFields { it.copy(alarmTime = alarmTime) }
                dismissDialog(dialogUiStateMutableFlow)
            },
            onDismiss = { dismissDialog(dialogUiStateMutableFlow) },
            onDismissRequest = { dismissDialog(dialogUiStateMutableFlow) },
            confirmButtonText = { stringResource(SharedResources.strings.ok) },
            dismissButtonText = { stringResource(SharedResources.strings.cancel) }
        )
    }
}

sealed interface IndividualEditUiState {
    data object Loading : IndividualEditUiState
    data class Ready(val formFields: IndividualEditFormFields) : IndividualEditUiState
}

data class IndividualEditFormFields(
    val firstName: String = "",
    val firstNameError: StringResource? = null,
    val lastName: String = "",
    val phoneNumber: String = "",
    val email: String = "",
    val emailError: StringResource? = null,
    val birthDate: LocalDate? = null,
    val birthDateError: StringResource? = null,
    val alarmTime: LocalTime? = null,
    val individualType: IndividualType = IndividualType.UNKNOWN,
    val individualTypeError: StringResource? = null,
    val available: Boolean = false
)
